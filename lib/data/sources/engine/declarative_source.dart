import 'dart:convert';
import 'dart:math';

import 'package:html/dom.dart' show Document, Element;
import 'package:html/parser.dart' as html_parser;

import '../../../core/errors/source_issue.dart';
import '../../../core/logging/redacting_logger.dart';
import '../../../core/network/gateway_cancel_token.dart';
import '../../../core/network/gateway_clock.dart';
import '../../../core/network/gateway_types.dart';
import '../../../core/network/request_gateway.dart';
import '../../../domain/entities/quality.dart';
import '../../../domain/entities/song.dart';
import '../../../domain/entities/stream_info.dart';
import 'extractor.dart';
import 'field_processor.dart';
import 'json_path.dart';
import 'signer.dart';
import 'source_config.dart';
import 'template.dart';

class DeclarativeSource {
  DeclarativeSource({
    required this.config,
    required this.gateway,
    this.logger,
    GatewayClock? clock,
    Random? random,
    String Function()? uuidGenerator,
    WbiKeyProvider? wbiKeyProvider,
  }) : clock = clock ?? gateway.clock,
       _variables = SourceVariables(
         config: config,
         cookieJar: gateway.cookies,
         clock: (clock ?? gateway.clock).now,
         random: random,
         uuidGenerator: uuidGenerator,
       ),
       _wbiKeys = wbiKeyProvider;

  final SourceConfig config;
  final RequestGateway gateway;
  final RedactingLogger? logger;
  final GatewayClock clock;
  final SourceVariables _variables;
  final WbiKeyProvider? _wbiKeys;

  bool _bootDone = false;
  Map<String, String> _bootVars = const {};
  Map<String, String> _bootHeaders = const {};
  String? _bootCookie;

  Future<List<Song>> search(
    String keyword, {
    int page = 0,
    int size = 20,
    GatewayCancelToken? cancelToken,
  }) async {
    await _tryBoot(cancelToken: cancelToken);
    if (config.search.via != null) {
      throw SourceIssue.unsupported(
        '${config.id} 的 search.via 需要 WebView 通道，M1 尚未实现',
        sourceId: config.id,
      );
    }
    final vars = _variables.searchVariables(
      keyword: keyword,
      page: page,
      size: size,
      extra: _bootVars,
    );
    var results = await _searchWithFallbacks(vars, cancelToken);
    var finalVars = vars;
    if (results.isEmpty &&
        config.search.retryFirstWord &&
        keyword.contains(' ')) {
      final first = keyword.trim().split(RegExp(r'\s+')).first;
      if (first.isNotEmpty && first != keyword) {
        logger?.info('source', '${config.id} 按首词重试：$first');
        final retryVars = _variables.searchVariables(
          keyword: first,
          page: page,
          size: size,
          extra: _bootVars,
        );
        results = await _searchWithFallbacks(retryVars, cancelToken);
        finalVars = retryVars;
      }
    }
    return _applyLimit(results, finalVars);
  }

  Future<List<Song>> _searchWithFallbacks(
    Map<String, String> vars,
    GatewayCancelToken? cancelToken,
  ) async {
    var results = await _searchOnce(config.search, vars, cancelToken: cancelToken);
    for (final fallback in config.search.fallbacks) {
      final min = fallback.min;
      if (min != null && results.length >= min) {
        continue;
      }
      final more = await _searchOnce(
        config.search,
        vars,
        cancelToken: cancelToken,
        paramOverrides: fallback.params,
        bodyOverrides: fallback.body,
      );
      results = _mergeById(results, more);
    }
    return results;
  }

  Future<List<Song>> _searchOnce(
    SearchSpec spec,
    Map<String, String> vars, {
    required GatewayCancelToken? cancelToken,
    Map<String, String> paramOverrides = const {},
    Map<String, String> bodyOverrides = const {},
  }) async {
    final url = spec.url;
    if (url == null || url.isEmpty) {
      throw SourceIssue.parse('${config.id} 的 search 缺少 url', sourceId: config.id);
    }
    final request = await _buildRequest(
      urlTemplate: url,
      method: spec.method,
      headerTemplates: spec.headers,
      paramTemplates: spec.params,
      bodyTemplates: spec.body,
      contentType: spec.contentType,
      sign: spec.sign,
      vars: vars,
      cancelToken: cancelToken,
      paramOverrides: paramOverrides,
      bodyOverrides: bodyOverrides,
    );
    GatewayResponse response;
    try {
      response = await _sendWithRetryOn(
        request: request,
        retryOn: spec.retryOn,
        retryTimes: spec.retryTimes,
        retryDelayMs: spec.retryDelayMs,
        cancelToken: cancelToken,
      );
    } on SourceIssue catch (issue) {
      final code = issue.statusCode;
      if (code != null && spec.emptyOn.contains(code)) {
        logger?.info('source', '搜索无结果（HTTP $code）');
        return const [];
      }
      rethrow;
    }
    final body = _decodeBody(response.body);
    final rows = RowExtractor.extract(spec, body, sourceId: config.id);
    final isJson = spec.regex == null && spec.dom == null;
    final filtered = RowExtractor.applyFilter(
      rows,
      spec.filter,
      isJson: isJson,
      logger: logger,
    );
    return _rowsToSongs(spec, filtered, vars: vars, isJson: isJson);
  }

  List<Song> _rowsToSongs(
    SearchSpec spec,
    List<ExtractedRow> rows, {
    required Map<String, String> vars,
    required bool isJson,
  }) {
    final songs = <Song>[];
    final idRule = spec.fields['id'];
    final titleRule = spec.fields['title'];
    if (idRule == null || titleRule == null) {
      return songs;
    }
    final durationRule = spec.fields['duration'];
    for (final row in rows) {
      final values = <String, String>{};
      var dropped = false;
      for (final entry in spec.fields.entries) {
        final rule = entry.value;
        String? raw = RowExtractor.extractRaw(rule, row);
        if (raw != null && rule.thenPath != null) {
          raw = FieldProcessor.applyThenPath(
            raw,
            rule.thenPath!,
            sourceId: config.id,
          );
        }
        final processed = FieldProcessor.process(
          raw,
          rule,
          variables: vars,
          sourceId: config.id,
        );
        if (processed == null) {
          dropped = true;
          break;
        }
        values[entry.key] = processed;
      }
      if (dropped) {
        continue;
      }
      final id = values['id'] ?? '';
      final title = values['title'] ?? '';
      if (id.isEmpty || title.isEmpty) {
        continue;
      }
      var extra = values['extra'] ?? '';
      if (isJson && spec.extraFields.isNotEmpty) {
        final extraValues = <String, String>{};
        var extraDropped = false;
        for (final entry in spec.extraFields.entries) {
          final rule = entry.value;
          final raw = RowExtractor.extractRaw(rule, row);
          final processed = FieldProcessor.process(
            raw,
            rule,
            variables: vars,
            sourceId: config.id,
          );
          if (processed == null) {
            extraDropped = true;
            break;
          }
          extraValues[entry.key] = processed;
        }
        if (extraDropped) {
          continue;
        }
        extra = jsonEncode(extraValues);
      }
      var durationMs = 0;
      final durationValue = values['duration'];
      if (durationValue != null) {
        durationMs = FieldProcessor.parseDurationMs(
          durationValue,
          durationRule?.unit ?? 'sec',
        );
      }
      songs.add(
        Song(
          id: id,
          sourceId: config.id,
          title: title,
          artist: values['artist'] ?? '',
          album: values['album'] ?? '',
          cover: FieldProcessor.applyCoverBase(
            values['cover'] ?? '',
            spec.coverBase,
          ),
          durationMs: durationMs,
          paid: FieldProcessor.parsePaid(values['paid']),
          extra: extra,
        ),
      );
    }
    return songs;
  }

  List<Song> _mergeById(List<Song> first, List<Song> second) {
    final seen = <String>{for (final song in first) song.id};
    final merged = <Song>[...first];
    for (final song in second) {
      if (seen.add(song.id)) {
        merged.add(song);
      }
    }
    return merged;
  }

  List<Song> _applyLimit(List<Song> songs, Map<String, String> vars) {
    final template = config.search.limit;
    if (template == null) {
      return songs;
    }
    final text = fillTemplate(template, vars, sourceId: config.id).trim();
    final limit = int.tryParse(text);
    if (limit == null || limit < 0 || songs.length <= limit) {
      return songs;
    }
    return songs.sublist(0, limit);
  }

  Future<StreamInfo?> resolveStream(
    Song song, {
    Quality? preferredQuality,
    GatewayCancelToken? cancelToken,
  }) async {
    final stream = config.stream;
    if (stream == null) {
      return null;
    }

    final live = stream.live;
    if (live != null && song.extra.startsWith(live.prefix)) {
      final bareId = song.extra.substring(live.prefix.length);
      final baseVars = _variables.songVariables(song, extra: _bootVars);
      final vars = <String, String>{...baseVars, 'songIdBare': bareId};
      final url = fillTemplate(live.url, vars, sourceId: config.id);
      final headers = fillTemplatedMap(
        live.headers,
        vars,
        sourceId: config.id,
      );
      if (stream.probe &&
          !await _probeUrl(url, headers, cancelToken: cancelToken)) {
        return null;
      }
      return StreamInfo(
        url: url,
        quality: Quality.parseOrDefault(live.quality, Quality.standard),
        format: live.format,
        headers: headers,
      );
    }

    if (stream.direct != null) {
      final vars = _variables.songVariables(song, extra: _bootVars);
      final url = fillTemplate(stream.direct!, vars, sourceId: config.id);
      if (url.isEmpty) {
        return null;
      }
      var quality = Quality.parseOrDefault(stream.quality, Quality.exhigh);
      var format = stream.format;
      if (stream.formatFromUrl) {
        format = _formatFromUrl(url) ?? format;
      }
      if (stream.qualityFromUrl) {
        quality = _qualityFromUrl(url, quality);
      }
      final headers = _playHeadersOf(
        stream,
        url,
        vars,
        baseHeaders: stream.headers,
      );
      if (stream.probe &&
          !await _probeUrl(url, headers, cancelToken: cancelToken)) {
        return null;
      }
      return StreamInfo(
        url: url,
        quality: quality,
        format: format,
        headers: headers,
      );
    }

    await _tryBoot(cancelToken: cancelToken);
    final baseVars = _variables.songVariables(song, extra: _bootVars);
    var vars = baseVars;
    if (stream.prepare != null) {
      final prepareVars = await _runPrepare(
        stream.prepare!,
        vars,
        cancelToken: cancelToken,
      );
      if (prepareVars == null) {
        return null;
      }
      vars = {...vars, ...prepareVars};
    }

    final baseTiers = stream.tiers.isNotEmpty
        ? stream.tiers
        : [
            TierSpec(quality: stream.quality, format: stream.format),
          ];
    final preferred =
        preferredQuality ??
        Quality.tryParse(stream.quality) ??
        Quality.exhigh;
    final low = <TierSpec>[];
    final high = <TierSpec>[];
    for (final tier in baseTiers) {
      final tierQuality = Quality.parseOrDefault(
        tier.quality ?? stream.quality,
        Quality.exhigh,
      );
      if (tierQuality.rank <= preferred.rank) {
        low.add(tier);
      } else {
        high.add(tier);
      }
    }
    final ordered = <TierSpec>[];
    if (low.isNotEmpty) {
      ordered.addAll(low);
    } else {
      ordered.add(baseTiers.last);
    }
    if (stream.tryAllTiers) {
      for (final tier in high) {
        if (!ordered.contains(tier)) {
          ordered.add(tier);
        }
      }
    }

    final responseCache = <String, GatewayResponse>{};
    SourceIssue? lastError;
    for (final tier in ordered) {
      final tierQuality = Quality.parseOrDefault(
        tier.quality ?? stream.quality,
        Quality.exhigh,
      );
      final tierFormat = tier.format ?? stream.format;
      try {
        final tierVars = <String, String>{...vars};
        for (final entry in tier.params.entries) {
          tierVars[entry.key] = fillTemplate(
            entry.value,
            vars,
            sourceId: config.id,
          );
        }
        final mergedParams = fillTemplatedMap(
          stream.params,
          tierVars,
          sourceId: config.id,
        );
        for (final entry in tier.params.entries) {
          mergedParams[entry.key] = fillTemplate(
            entry.value,
            tierVars,
            sourceId: config.id,
          );
        }
        String? emptyKey;
        for (final entry in mergedParams.entries) {
          if (entry.value.isEmpty) {
            emptyKey = entry.key;
            break;
          }
        }
        if (emptyKey != null) {
          logger?.info(
            'source',
            '跳过 ${tierQuality.wireName} 档：$emptyKey 为空',
          );
          continue;
        }

        final urlTemplate = stream.url;
        if (urlTemplate == null || urlTemplate.isEmpty) {
          throw SourceIssue.parse('${config.id} 的 stream 缺少 url', sourceId: config.id);
        }
        final request = await _buildRequest(
          urlTemplate: urlTemplate,
          method: stream.method,
          headerTemplates: stream.headers,
          paramTemplates: stream.params,
          bodyTemplates: stream.body,
          contentType: stream.contentType,
          sign: stream.sign,
          vars: tierVars,
          cancelToken: cancelToken,
          paramOverrides: tier.params,
          follow: stream.follow,
        );
        final key = _requestKey(request);
        GatewayResponse? response = responseCache[key];
        if (response == null) {
          response = await gateway.send(request);
          responseCache[key] = response;
        }
        final body = _decodeBody(response.body);

        String? url;
        String? urlPathForLog;
        if (stream.follow) {
          final finalUrl = response.uri.toString();
          final notHost = stream.followNotHost;
          if (notHost != null &&
              notHost.isNotEmpty &&
              finalUrl.toLowerCase().contains(notHost.toLowerCase())) {
            logger?.warning('source', '${config.id} follow 未离开壳站：${response.uri.host}');
            continue;
          }
          url = finalUrl;
        } else if (stream.matchPatterns != null &&
            stream.matchPatterns!.isNotEmpty) {
          final parts = <String>[];
          var matched = true;
          for (final pattern in stream.matchPatterns!) {
            final regex = FieldProcessor.compileRegex(
              pattern,
              config.id,
              dotAll: true,
              multiLine: true,
            );
            final match = regex.firstMatch(body);
            if (match == null) {
              matched = false;
              break;
            }
            final part = match.groupCount >= 1
                ? match.group(1)
                : match.group(0);
            if (part == null) {
              matched = false;
              break;
            }
            parts.add(part);
          }
          if (!matched) {
            continue;
          }
          url = parts.join(stream.join);
        } else {
          final effectiveUrlPath = tier.urlPath ?? stream.urlPath;
          urlPathForLog = effectiveUrlPath;
          if (effectiveUrlPath == null || effectiveUrlPath.isEmpty) {
            url = null;
          } else {
            final root = _tryDecodeJson(body);
            if (root == null) {
              logger?.warning(
                'source',
                '${config.id} 取流响应不是 JSON（urlPath=$effectiveUrlPath）：${_preview(body)}',
              );
              continue;
            }
            url = _resolveJsonCandidates(root, effectiveUrlPath);
          }
        }
        if (url == null || url.isEmpty) {
          logger?.warning(
            'source',
            '${config.id} 取流未拿到直链（urlPath=${urlPathForLog ?? ''}）：响应前120字符：${_preview(body)}',
          );
          continue;
        }
        var resolvedUrl = url;
        for (final pair in stream.replace) {
          if (pair.$1.isNotEmpty) {
            resolvedUrl = resolvedUrl.replaceAll(pair.$1, pair.$2);
          }
        }
        if (!resolvedUrl.startsWith('http')) {
          logger?.warning(
            'source',
            '${config.id} 取流地址不是 http（urlPath=${urlPathForLog ?? ''}）：$resolvedUrl；响应前120字符：${_preview(body)}',
          );
          continue;
        }

        final root = _tryDecodeJson(body);
        var quality = tierQuality;
        if (stream.qualityBy.isNotEmpty && root != null) {
          final matchedQuality = _qualityFromResponse(stream.qualityBy, root);
          if (matchedQuality != null) {
            quality = matchedQuality;
          }
        }
        var format = tierFormat;
        final formatFromPath = tier.formatFrom ?? stream.formatFrom;
        final formatFromValue = (formatFromPath != null &&
                formatFromPath.isNotEmpty &&
                root != null)
            ? _resolveJsonCandidates(root, formatFromPath)
            : null;
        if (formatFromValue != null && formatFromValue.isNotEmpty) {
          format = formatFromValue;
        } else if (stream.formatFromUrl) {
          format = _formatFromUrl(resolvedUrl) ?? tierFormat;
        }
        if (stream.qualityFromUrl) {
          quality = _qualityFromUrl(resolvedUrl, quality);
        }
        var sizeBytes = 0;
        final sizeFromPath = tier.sizeFrom ?? stream.sizeFrom;
        if (sizeFromPath != null && sizeFromPath.isNotEmpty && root != null) {
          sizeBytes = FieldProcessor.parseSizeBytes(
            _resolveJsonCandidates(root, sizeFromPath),
          );
        }
        final headers = _playHeadersOf(
          stream,
          resolvedUrl,
          tierVars,
          baseHeaders: stream.playHeaders ?? stream.headers,
        );
        if (stream.probe && stream.method.toUpperCase() == 'GET') {
          final alive = await _probeUrl(
            resolvedUrl,
            headers,
            cancelToken: cancelToken,
          );
          if (!alive) {
            logger?.warning(
              'source',
              '${config.id} 直链探活失败（${tierQuality.wireName}）',
            );
            continue;
          }
        }
        return StreamInfo(
          url: resolvedUrl,
          quality: quality,
          format: format,
          headers: headers,
          sizeBytes: sizeBytes,
        );
      } on SourceIssue catch (issue) {
        if (issue.kind == IssueKind.cancelled) {
          rethrow;
        }
        lastError = issue;
        logger?.warning(
          'source',
          '${config.id} 取流失败（${tierQuality.wireName}）：${issue.message}',
        );
        continue;
      }
    }
    if (lastError != null) {
      throw lastError;
    }
    return null;
  }

  Future<Map<String, String>?> _runPrepare(
    StepSpec step,
    Map<String, String> vars, {
    required GatewayCancelToken? cancelToken,
  }) async {
    if (step.poll != null) {
      logger?.warning('source', '${config.id} 的 prepare.poll 暂未实现');
      return null;
    }
    try {
      final request = await _buildStepRequest(
        step,
        vars,
        cancelToken: cancelToken,
      );
      final response = await gateway.send(request);
      final body = _decodeBody(response.body);
      final result = <String, String>{};
      for (final entry in step.take.entries) {
        final value = FieldProcessor.extractFromResponse(
          body: body,
          rule: entry.value,
          variables: vars,
          sourceId: config.id,
        );
        if (value == null || value.isEmpty) {
          logger?.warning('source', '${config.id} 前置请求缺字段：${entry.key}');
          return null;
        }
        result['p.${entry.key}'] = value;
      }
      return result;
    } on SourceIssue catch (issue) {
      if (issue.kind == IssueKind.cancelled) {
        rethrow;
      }
      logger?.warning('source', '${config.id} 前置请求失败：${issue.message}');
      return null;
    } catch (error) {
      logger?.warning('source', '${config.id} 前置请求失败：$error');
      return null;
    }
  }

  Future<String?> lyric(
    Song song, {
    GatewayCancelToken? cancelToken,
  }) async {
    final lyricSpec = config.lyric;
    if (lyricSpec == null || lyricSpec.download == null) {
      return null;
    }
    try {
      await _tryBoot(cancelToken: cancelToken);
      var vars = _variables.songVariables(song, extra: _bootVars);
      final searchSpec = lyricSpec.search;
      if (searchSpec != null) {
        final request = await _buildRequest(
          urlTemplate: searchSpec.url,
          method: searchSpec.method,
          headerTemplates: searchSpec.headers,
          paramTemplates: searchSpec.params,
          bodyTemplates: searchSpec.body,
          contentType: searchSpec.contentType,
          sign: null,
          vars: vars,
          cancelToken: cancelToken,
        );
        final response = await gateway.send(request);
        final body = _decodeBody(response.body);
        final root = _tryDecodeJson(body);
        if (root == null) {
          return null;
        }
        Object? candidate = root;
        final listPath = searchSpec.listPath;
        if (listPath != null && listPath.isNotEmpty) {
          candidate = JsonPath.resolve(root, listPath);
        }
        if (candidate == null) {
          return null;
        }
        final idValue = FieldProcessor.scalarToString(
          JsonPath.resolve(candidate, searchSpec.idPath),
        );
        final keyValue = FieldProcessor.scalarToString(
          JsonPath.resolve(candidate, searchSpec.keyPath),
        );
        if (idValue == null ||
            idValue.isEmpty ||
            keyValue == null ||
            keyValue.isEmpty) {
          return null;
        }
        vars = {...vars, 'id': idValue, 'key': keyValue};
      }

      final download = lyricSpec.download!;
      final request = await _buildRequest(
        urlTemplate: download.url,
        method: download.method,
        headerTemplates: download.headers,
        paramTemplates: download.params,
        bodyTemplates: download.body,
        contentType: download.contentType,
        sign: null,
        vars: vars,
        cancelToken: cancelToken,
      );
      final response = await gateway.send(request);
      final body = _decodeBody(response.body);
      String? content;
      if (download.selector != null && download.selector!.isNotEmpty) {
        content = _extractLyricBySelector(body, download.selector!);
      } else if (download.contentPath.isEmpty) {
        content = body;
      } else {
        final root = _tryDecodeJson(body);
        if (root == null) {
          return null;
        }
        content = FieldProcessor.scalarToString(
          JsonPath.resolve(root, download.contentPath),
        );
      }
      if (content == null) {
        return null;
      }
      if (download.base64) {
        final decoded = decodeBase64Lenient(content);
        if (decoded == null) {
          return null;
        }
        content = decoded;
      }
      if (!content.contains(download.mustContain)) {
        return null;
      }
      return content;
    } catch (error) {
      logger?.debug('source', '${config.id} 歌词获取失败：$error');
      return null;
    }
  }

  Future<int?> enrichDuration(
    Song song, {
    GatewayCancelToken? cancelToken,
  }) async {
    final enrich = config.enrich;
    if (enrich == null) {
      return null;
    }
    try {
      await _tryBoot(cancelToken: cancelToken);
      final vars = _variables.songVariables(song, extra: _bootVars);
      final url = fillTemplate(enrich.url, vars, sourceId: config.id);
      final headers = <String, String>{};
      _applyBootHeaders(headers);
      final response = await gateway.send(
        GatewayRequest(
          url: url,
          method: 'GET',
          sourceId: config.id,
          headers: headers,
          cancelToken: cancelToken,
        ),
      );
      final body = _decodeBody(response.body);
      final root = _tryDecodeJson(body);
      if (root == null) {
        return null;
      }
      final raw = FieldProcessor.scalarToString(
        JsonPath.resolve(root, enrich.durationPath),
      );
      if (raw == null || raw.trim().isEmpty) {
        return null;
      }
      final number = double.tryParse(raw.trim());
      if (number == null || number <= 0) {
        return null;
      }
      if (enrich.unit == 'ms') {
        return number.toInt();
      }
      return (number * 1000).toInt();
    } catch (error) {
      logger?.debug('source', '${config.id} 补时长失败：$error');
      return null;
    }
  }

  String? _extractLyricBySelector(String body, String selector) {
    Document document;
    try {
      document = html_parser.parse(body);
    } catch (_) {
      return null;
    }
    Element? target;
    for (final candidate in selector.split('|')) {
      final trimmed = candidate.trim();
      if (trimmed.isEmpty) {
        continue;
      }
      try {
        target = document.querySelector(trimmed);
      } catch (_) {
        target = null;
      }
      if (target != null) {
        break;
      }
    }
    if (target == null) {
      return null;
    }
    var html = target.innerHtml;
    html = html.replaceAll(RegExp(r'<br\s*/?>', caseSensitive: false), '\n');
    var text = html.replaceAll(RegExp(r'<[^>]+>'), '');
    text = decodeHtmlEntities(text);
    return text.trim();
  }

  Future<bool> _probeUrl(
    String url,
    Map<String, String> headers, {
    required GatewayCancelToken? cancelToken,
  }) async {
    final probeHeaders = <String, String>{...headers, 'Range': 'bytes=0-0'};
    try {
      await gateway.send(
        GatewayRequest(
          url: url,
          method: 'GET',
          sourceId: config.id,
          headers: probeHeaders,
          cancelToken: cancelToken,
        ),
      );
      return true;
    } on SourceIssue catch (issue) {
      if (issue.kind == IssueKind.cancelled) {
        rethrow;
      }
      final code = issue.statusCode;
      if (code == 416) {
        return true;
      }
      if (code != null && code >= 200 && code < 300) {
        return true;
      }
      return false;
    }
  }

  Map<String, String> _playHeadersOf(
    StreamSpec stream,
    String url,
    Map<String, String> vars, {
    required Map<String, String> baseHeaders,
  }) {
    final headers = fillTemplatedMap(
      baseHeaders,
      vars,
      sourceId: config.id,
    );
    final host = (Uri.tryParse(url)?.host ?? '').toLowerCase();
    if (host.isEmpty) {
      return headers;
    }
    final toRemove = <String>{};
    for (final entry in stream.playHeadersOff.entries) {
      if (host.contains(entry.key.toLowerCase())) {
        for (final name in entry.value) {
          toRemove.add(name.toLowerCase());
        }
      }
    }
    if (toRemove.isNotEmpty) {
      headers.removeWhere(
        (key, value) => toRemove.contains(key.toLowerCase()),
      );
    }
    return headers;
  }

  Quality? _qualityFromResponse(List<QualityRule> rules, Object? root) {
    for (final rule in rules) {
      final text = FieldProcessor.scalarToString(
        JsonPath.resolve(root, rule.path),
      );
      if (text == null) {
        continue;
      }
      final equals = rule.equals;
      if (equals != null && equals.isNotEmpty) {
        if (text.toLowerCase() == equals.toLowerCase()) {
          return rule.quality;
        }
        continue;
      }
      final contains = rule.contains;
      if (contains != null && contains.isNotEmpty) {
        if (text.toLowerCase().contains(contains.toLowerCase())) {
          return rule.quality;
        }
        continue;
      }
      final min = rule.min;
      if (min != null) {
        final number = _toLongThenDouble(text);
        if (number != null && number >= min) {
          return rule.quality;
        }
      }
    }
    return null;
  }

  double? _toLongThenDouble(String value) {
    final trimmed = value.trim();
    final asInt = int.tryParse(trimmed);
    if (asInt != null) {
      return asInt.toDouble();
    }
    return double.tryParse(trimmed);
  }

  String? _formatFromUrl(String url) {
    final path = (Uri.tryParse(url)?.path ?? url).toLowerCase();
    if (path.endsWith('.flac')) {
      return 'flac';
    }
    if (path.endsWith('.ogg')) {
      return 'ogg';
    }
    if (path.endsWith('.m4a')) {
      return 'm4a';
    }
    return null;
  }

  Quality _qualityFromUrl(String url, Quality fallback) {
    final path = (Uri.tryParse(url)?.path ?? url).toLowerCase();
    if (path.endsWith('.flac') ||
        path.endsWith('.wav') ||
        path.endsWith('.ape') ||
        path.endsWith('.aiff')) {
      return Quality.lossless;
    }
    if (path.endsWith('.mp3') ||
        path.endsWith('.m4a') ||
        path.endsWith('.aac')) {
      return Quality.high;
    }
    return fallback;
  }

  Future<void> _tryBoot({required GatewayCancelToken? cancelToken}) async {
    if (config.boot == null || _bootDone) {
      return;
    }
    try {
      await _runBoot(cancelToken: cancelToken);
    } on SourceIssue catch (issue) {
      if (issue.kind == IssueKind.cancelled) {
        rethrow;
      }
      logger?.warning('source', '${config.id} boot 引导失败：${issue.message}');
    } catch (error) {
      logger?.warning('source', '${config.id} boot 引导失败：$error');
    }
  }

  Future<void> _runBoot({required GatewayCancelToken? cancelToken}) async {
    final boot = config.boot!;
    final step = boot.step;
    if (step.poll != null) {
      throw SourceIssue.unsupported(
        '${config.id} 的 boot.poll 暂未实现',
        sourceId: config.id,
      );
    }
    final vars = _variables.bootVariables(extra: _bootVars);
    final request = await _buildStepRequest(
      step,
      vars,
      cancelToken: cancelToken,
    );
    final response = await gateway.send(request);
    final body = _decodeBody(response.body);
    final taken = <String, String>{};
    for (final entry in step.take.entries) {
      final value = FieldProcessor.extractFromResponse(
        body: body,
        rule: entry.value,
        variables: vars,
        sourceId: config.id,
      );
      if (value == null || value.isEmpty) {
        throw SourceIssue.parse(
          '${config.id} 的 boot 缺少字段：${entry.key}',
          sourceId: config.id,
        );
      }
      taken[entry.key] = value;
    }
    final headers = <String, String>{};
    for (final entry in boot.header.entries) {
      final value = taken[entry.value];
      if (value == null || value.isEmpty) {
        throw SourceIssue.parse(
          '${config.id} 的 boot.header 引用了缺失的变量 ${entry.value}',
          sourceId: config.id,
        );
      }
      headers[entry.key] = value;
    }
    String? cookie;
    final cookieVar = boot.cookieVar;
    if (cookieVar != null) {
      final value = taken[cookieVar];
      if (value == null || value.isEmpty || !value.contains('=')) {
        throw SourceIssue.parse(
          '${config.id} 的 boot.cookie 指向无效变量 $cookieVar',
          sourceId: config.id,
        );
      }
      cookie = value;
    }
    _bootVars = taken;
    _bootHeaders = headers;
    _bootCookie = cookie;
    _bootDone = true;
    logger?.info('source', '${config.id} boot 完成');
  }

  Future<GatewayRequest> _buildStepRequest(
    StepSpec step,
    Map<String, String> vars, {
    required GatewayCancelToken? cancelToken,
  }) {
    return _buildRequest(
      urlTemplate: step.url,
      method: step.method,
      headerTemplates: step.headers,
      paramTemplates: step.params,
      bodyTemplates: step.body,
      contentType: step.contentType,
      sign: null,
      vars: vars,
      cancelToken: cancelToken,
      bodyJson: step.bodyJson,
    );
  }

  Future<GatewayRequest> _buildRequest({
    required String urlTemplate,
    required String method,
    required Map<String, String> headerTemplates,
    required Map<String, String> paramTemplates,
    required Map<String, String> bodyTemplates,
    required String? contentType,
    required SignSpec? sign,
    required Map<String, String> vars,
    required GatewayCancelToken? cancelToken,
    Map<String, String> paramOverrides = const {},
    Map<String, String> bodyOverrides = const {},
    String? bodyJson,
    bool follow = false,
  }) async {
    final url = fillTemplate(urlTemplate, vars, sourceId: config.id);
    final headers = fillTemplatedMap(
      headerTemplates,
      vars,
      sourceId: config.id,
    );
    final params = fillTemplatedMap(
      paramTemplates,
      vars,
      sourceId: config.id,
    );
    for (final entry in paramOverrides.entries) {
      params[entry.key] = fillTemplate(
        entry.value,
        vars,
        sourceId: config.id,
      );
    }
    final body = fillTemplatedMap(
      bodyTemplates,
      vars,
      sourceId: config.id,
    );
    for (final entry in bodyOverrides.entries) {
      body[entry.key] = fillTemplate(
        entry.value,
        vars,
        sourceId: config.id,
      );
    }
    _applyBootHeaders(headers);
    if (follow && _findHeaderKey(headers, 'range') == null) {
      headers['Range'] = 'bytes=0-1';
    }
    var finalUrl = url;
    var queryParameters = params;
    if (sign != null) {
      final signResult = await Signs.apply(
        spec: sign,
        params: params,
        path: Uri.tryParse(url)?.path ?? '/',
        sourceId: config.id,
        variables: vars,
        gateway: gateway,
        wbiKeyProvider: _wbiKeys,
        now: clock.now(),
      );
      if (signResult.rawQuery != null) {
        final separator = url.contains('?')
            ? (url.endsWith('?') || url.endsWith('&') ? '' : '&')
            : '?';
        finalUrl = '$url$separator${signResult.rawQuery}';
        queryParameters = const {};
      } else {
        queryParameters = signResult.params;
      }
    }
    String? requestBody;
    String? requestContentType;
    if (body.isNotEmpty) {
      final declared = (contentType ?? '').toLowerCase();
      if (declared.contains('json')) {
        requestBody = jsonEncode(body);
        requestContentType = contentType ?? 'application/json';
      } else {
        requestBody = body.entries
            .map(
              (entry) =>
                  '${Uri.encodeQueryComponent(entry.key)}=${Uri.encodeQueryComponent(entry.value)}',
            )
            .join('&');
        requestContentType =
            contentType ?? 'application/x-www-form-urlencoded';
      }
    } else if (bodyJson != null) {
      requestBody = bodyJson;
      requestContentType = contentType;
    }
    return GatewayRequest(
      url: finalUrl,
      method: method.toUpperCase(),
      sourceId: config.id,
      headers: headers,
      queryParameters: queryParameters,
      body: requestBody,
      contentType: requestContentType,
      cancelToken: cancelToken,
    );
  }

  void _applyBootHeaders(Map<String, String> headers) {
    final cookie = _bootCookie;
    if (cookie != null &&
        cookie.isNotEmpty &&
        _findHeaderKey(headers, 'cookie') == null) {
      headers['Cookie'] = cookie;
    }
    for (final entry in _bootHeaders.entries) {
      if (_findHeaderKey(headers, entry.key) == null) {
        headers[entry.key] = entry.value;
      }
    }
  }

  static String? _findHeaderKey(Map<String, String> headers, String name) {
    final lower = name.toLowerCase();
    for (final key in headers.keys) {
      if (key.toLowerCase() == lower) {
        return key;
      }
    }
    return null;
  }

  String _requestKey(GatewayRequest request) {
    final query = request.queryParameters.entries
        .map((entry) => '${entry.key}=${entry.value}')
        .toList()
      ..sort();
    final headers = request.headers.entries
        .map((entry) => '${entry.key.toLowerCase()}:${entry.value}')
        .toList()
      ..sort();
    return '${request.method.toUpperCase()}|${request.url}|'
        '${query.join('&')}|${request.body ?? ''}|${headers.join('|')}';
  }

  Future<GatewayResponse> _sendWithRetryOn({
    required GatewayRequest request,
    required Set<int> retryOn,
    required int retryTimes,
    required int retryDelayMs,
    required GatewayCancelToken? cancelToken,
  }) async {
    var attempt = 0;
    while (true) {
      try {
        return await gateway.send(request);
      } on SourceIssue catch (issue) {
        final code = issue.statusCode;
        if (code != null && retryOn.contains(code) && attempt < retryTimes) {
          attempt += 1;
          logger?.info(
            'source',
            '${config.id} 收到 HTTP $code，第 $attempt/$retryTimes 次退避重试',
          );
          await _sleep(
            Duration(milliseconds: retryDelayMs < 0 ? 0 : retryDelayMs),
            cancelToken,
          );
          continue;
        }
        rethrow;
      }
    }
  }

  Future<void> _sleep(
    Duration duration,
    GatewayCancelToken? cancelToken,
  ) async {
    if (cancelToken?.isCancelled ?? false) {
      throw SourceIssue.cancelled(sourceId: config.id);
    }
    if (duration <= Duration.zero) {
      return;
    }
    if (cancelToken == null) {
      await clock.sleep(duration);
      return;
    }
    final cancelled = await Future.any<bool>([
      clock.sleep(duration).then((_) => false),
      cancelToken.whenCancelled.then((_) => true),
    ]);
    if (cancelled) {
      throw SourceIssue.cancelled(sourceId: config.id);
    }
  }

  String _decodeBody(String body) {
    final decode = config.decode;
    if (decode == null || decode == 'none') {
      return body;
    }
    if (decode == 'migu') {
      throw SourceIssue.unsupported(
        '${config.id} 使用了 decode: migu，M1 尚未实现咪咕解密',
        sourceId: config.id,
      );
    }
    throw SourceIssue.parse(
      '${config.id} 不认识的 decode：$decode',
      sourceId: config.id,
    );
  }

  String? _resolveJsonCandidates(Object? root, String path) {
    for (final candidate in path.split('|')) {
      final trimmed = candidate.trim();
      if (trimmed.isEmpty) {
        continue;
      }
      final text = FieldProcessor.scalarToString(
        JsonPath.resolve(root, trimmed),
      );
      if (text != null && text.isNotEmpty) {
        return text;
      }
    }
    return null;
  }

  Object? _tryDecodeJson(String body) {
    if (body.trim().isEmpty) {
      return null;
    }
    try {
      return jsonDecode(body);
    } on FormatException {
      return null;
    }
  }

  String _preview(String body) {
    final singleLine = body.replaceAll(RegExp(r'\s+'), ' ').trim();
    if (singleLine.length <= 120) {
      return singleLine;
    }
    return singleLine.substring(0, 120);
  }
}
