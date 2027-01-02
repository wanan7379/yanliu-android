import 'dart:convert';

import '../../../core/errors/source_issue.dart';
import '../../../domain/entities/quality.dart';
import 'signer.dart';
import 'source_config.dart';

Map<String, dynamic>? _asMap(Object? value) {
  if (value is Map<String, dynamic>) {
    return value;
  }
  if (value is Map<Object?, Object?>) {
    final result = <String, dynamic>{};
    for (final entry in value.entries) {
      result['${entry.key}'] = entry.value;
    }
    return result;
  }
  return null;
}

String? _stringValue(Object? value) {
  if (value == null) {
    return null;
  }
  if (value is String) {
    return value;
  }
  if (value is num || value is bool) {
    return value.toString();
  }
  return null;
}

int? _intValue(Object? value) {
  if (value is int) {
    return value;
  }
  if (value is num) {
    return value.toInt();
  }
  if (value is String) {
    return int.tryParse(value.trim());
  }
  return null;
}

double? _doubleValue(Object? value) {
  if (value is num) {
    return value.toDouble();
  }
  if (value is String) {
    return double.tryParse(value.trim());
  }
  return null;
}

bool? _boolValue(Object? value) {
  if (value is bool) {
    return value;
  }
  return null;
}

Map<String, dynamic>? _optionalObject(
  Map<String, dynamic> raw,
  String key, {
  String? sourceId,
}) {
  final value = raw[key];
  if (value == null) {
    return null;
  }
  final map = _asMap(value);
  if (map == null) {
    throw SourceIssue.parse('$key 必须是对象', sourceId: sourceId);
  }
  return map;
}

Map<String, String> _stringMap(
  Object? value, {
  required String context,
  String? sourceId,
}) {
  if (value == null) {
    return const {};
  }
  final map = _asMap(value);
  if (map == null) {
    throw SourceIssue.parse('$context 必须是对象', sourceId: sourceId);
  }
  final result = <String, String>{};
  for (final entry in map.entries) {
    final raw = entry.value;
    if (raw == null) {
      continue;
    }
    final text = _stringValue(raw);
    if (text == null) {
      throw SourceIssue.parse(
        '$context.${entry.key} 必须是字符串',
        sourceId: sourceId,
      );
    }
    result[entry.key] = text;
  }
  return result;
}

List<String> _stringList(
  Object? value, {
  required String context,
  String? sourceId,
}) {
  if (value == null) {
    return const [];
  }
  if (value is! List<Object?>) {
    throw SourceIssue.parse('$context 必须是数组', sourceId: sourceId);
  }
  final result = <String>[];
  for (final item in value) {
    final text = _stringValue(item);
    if (text != null) {
      result.add(text);
    }
  }
  return result;
}

Set<int> _intSet(
  Object? value, {
  required String context,
  String? sourceId,
}) {
  if (value == null) {
    return const {};
  }
  if (value is! List<Object?>) {
    throw SourceIssue.parse('$context 必须是数组', sourceId: sourceId);
  }
  final result = <int>{};
  for (final item in value) {
    final number = _intValue(item);
    if (number != null) {
      result.add(number);
    }
  }
  return result;
}

List<(String, String)> _replaceList(
  Object? value, {
  required String context,
  String? sourceId,
}) {
  if (value == null) {
    return const [];
  }
  if (value is! List<Object?>) {
    throw SourceIssue.parse('$context 必须是数组', sourceId: sourceId);
  }
  final result = <(String, String)>[];
  for (final item in value) {
    if (item is List<Object?> && item.length >= 2) {
      final from = _stringValue(item[0]);
      final to = _stringValue(item[1]);
      if (from != null && to != null) {
        result.add((from, to));
        continue;
      }
    }
    throw SourceIssue.parse('$context 每项必须是 [from, to]', sourceId: sourceId);
  }
  return result;
}

class SourceConfigParser {
  const SourceConfigParser._();

  static SourceConfig parse(Map<String, dynamic> raw) {
    final id = _stringValue(raw['id']);
    if (id == null || id.isEmpty) {
      throw SourceIssue.parse('配置缺少 id');
    }
    if (!RegExp(r'^[A-Za-z0-9_-]+$').hasMatch(id)) {
      throw SourceIssue.parse('源 id 只允许字母、数字、下划线和横线：$id', sourceId: id);
    }
    final schemaValue = raw['schema'];
    if (schemaValue != null && (schemaValue is! int || schemaValue != 1)) {
      throw SourceIssue.parse('只支持 schema 1，写的是「$schemaValue」', sourceId: id);
    }

    final displayNameRaw = _stringValue(raw['displayName']);
    final displayName =
        displayNameRaw == null || displayNameRaw.isEmpty ? id : displayNameRaw;
    final group = _stringValue(raw['group']) ?? '聚合';
    final note = _stringValue(raw['note']) ?? '';
    final probeUrl = _stringValue(raw['probeUrl']);
    final musicdlClient = _stringValue(raw['musicdlClient']);
    final login = _boolValue(raw['login']) ?? false;

    final kindCandidates = _stringList(
      raw['kinds'],
      context: 'kinds',
      sourceId: id,
    );
    final kinds = kindCandidates
        .where((kind) => SourceConfig.validKinds.contains(kind))
        .toList();
    if (kinds.isEmpty) {
      kinds.add('AUDIO');
    }

    final qualityCandidates = _stringList(
      raw['qualities'],
      context: 'qualities',
      sourceId: id,
    );
    final qualities = qualityCandidates
        .map(Quality.tryParse)
        .whereType<Quality>()
        .toList();
    final effectiveQualities =
        qualities.isEmpty ? Quality.defaultDeclared : qualities;

    final vars = _stringMap(raw['vars'], context: 'vars', sourceId: id);

    final searchRaw = _optionalObject(raw, 'search', sourceId: id);
    if (searchRaw == null) {
      throw SourceIssue.parse('缺 search 段', sourceId: id);
    }
    final search = _parseSearch(searchRaw, id);

    final streamRaw = _optionalObject(raw, 'stream', sourceId: id);
    final stream = streamRaw == null ? null : _parseStream(streamRaw, id);

    final lyricRaw = _optionalObject(raw, 'lyric', sourceId: id);
    final lyric = lyricRaw == null ? null : _parseLyric(lyricRaw, id);

    final bootRaw = _optionalObject(raw, 'boot', sourceId: id);
    final boot = bootRaw == null ? null : _parseBoot(bootRaw, id);

    final cookieVarsRaw = _optionalObject(raw, 'cookieVars', sourceId: id);
    final cookieVars = <String, CookieVarSpec>{};
    if (cookieVarsRaw != null) {
      for (final entry in cookieVarsRaw.entries) {
        final obj = _asMap(entry.value);
        if (obj == null) {
          throw SourceIssue.parse(
            'cookieVars.${entry.key} 必须是对象',
            sourceId: id,
          );
        }
        final domain = _stringValue(obj['domain']);
        if (domain == null || domain.isEmpty) {
          throw SourceIssue.parse(
            'cookieVars.${entry.key} 缺少 domain',
            sourceId: id,
          );
        }
        cookieVars[entry.key] = CookieVarSpec(
          domain: domain,
          pattern: _stringValue(obj['pattern']),
          group: _intValue(obj['group']) ?? 1,
          trimStart: _stringValue(obj['trimStart']),
          defaultValue:
              _stringValue(obj['default']) ?? _stringValue(obj['defaultValue']),
        );
      }
    }

    final decode = _stringValue(raw['decode']);

    final enrichRaw = _optionalObject(raw, 'enrich', sourceId: id);
    EnrichSpec? enrich;
    if (enrichRaw != null) {
      final url = _stringValue(enrichRaw['url']);
      final durationPath = _stringValue(enrichRaw['durationPath']);
      if (url == null || url.isEmpty) {
        throw SourceIssue.parse('enrich 缺少 url', sourceId: id);
      }
      if (durationPath == null || durationPath.isEmpty) {
        throw SourceIssue.parse('enrich 缺少 durationPath', sourceId: id);
      }
      enrich = EnrichSpec(
        url: url,
        durationPath: durationPath,
        unit: _stringValue(enrichRaw['unit']) ?? 's',
      );
    }

    return SourceConfig(
      schema: 1,
      id: id,
      displayName: displayName,
      group: group,
      note: note,
      probeUrl: probeUrl,
      musicdlClient: musicdlClient,
      login: login,
      kinds: kinds,
      qualities: effectiveQualities,
      vars: vars,
      search: search,
      stream: stream,
      lyric: lyric,
      boot: boot,
      cookieVars: cookieVars,
      decode: decode,
      enrich: enrich,
    );
  }

  static SearchSpec _parseSearch(Map<String, dynamic> raw, String id) {
    final viaRaw = _optionalObject(raw, 'via', sourceId: id);
    ViaSpec? via;
    if (viaRaw != null) {
      final web = _stringValue(viaRaw['web']);
      final match = _stringValue(viaRaw['match']);
      if (web == null || web.isEmpty) {
        throw SourceIssue.parse('search.via 缺少 web', sourceId: id);
      }
      if (match == null || match.isEmpty) {
        throw SourceIssue.parse('search.via 缺少 match', sourceId: id);
      }
      var wait = _intValue(viaRaw['wait']) ?? 20000;
      if (wait < 2000) {
        wait = 2000;
      }
      if (wait > 120000) {
        wait = 120000;
      }
      via = ViaSpec(
        web: web,
        match: match,
        waitMs: wait,
        cookieHost: _stringValue(viaRaw['cookieHost']),
        mobileUa: _boolValue(viaRaw['mobileUa']) ?? true,
        click: _stringValue(viaRaw['click']),
      );
    }

    final url = _stringValue(raw['url']);
    if (via == null && (url == null || url.isEmpty)) {
      throw SourceIssue.parse('search 缺少 url', sourceId: id);
    }
    final method = _stringValue(raw['method']) ?? 'GET';
    final headers = _stringMap(
      raw['headers'],
      context: 'search.headers',
      sourceId: id,
    );
    final params = _stringMap(
      raw['params'],
      context: 'search.params',
      sourceId: id,
    );
    final body = _stringMap(raw['body'], context: 'search.body', sourceId: id);
    final contentType = _stringValue(raw['contentType']);
    final rawFlag = _boolValue(raw['raw']) ?? false;
    final limit = _stringValue(raw['limit']);
    final coverBase = _stringValue(raw['coverBase']);

    final regexRaw = _optionalObject(raw, 'regex', sourceId: id);
    final domRaw = _optionalObject(raw, 'dom', sourceId: id);
    final listPath = _stringValue(raw['listPath']);

    RegexExtractSpec? regexSpec;
    DomExtractSpec? domSpec;
    if (regexRaw != null) {
      final items = _stringValue(regexRaw['items']);
      if (items == null || items.isEmpty) {
        throw SourceIssue.parse('search.regex 缺少 items', sourceId: id);
      }
      final dotall = _boolValue(regexRaw['dotall']) ?? true;
      final multiline = _boolValue(regexRaw['multiline']) ?? true;
      try {
        RegExp(items, dotAll: dotall, multiLine: multiline);
      } catch (error) {
        throw SourceIssue.parse(
          '$id 的 regex.items 写错了：$error',
          sourceId: id,
          cause: error,
        );
      }
      regexSpec = RegexExtractSpec(
        items: items,
        dotall: dotall,
        multiline: multiline,
      );
    } else if (domRaw != null) {
      final items = _stringValue(domRaw['items']);
      if (items == null || items.isEmpty) {
        throw SourceIssue.parse('search.dom 缺少 items', sourceId: id);
      }
      domSpec = DomExtractSpec(items: items);
    } else if (listPath == null) {
      throw SourceIssue.parse(
        'search 必须给 listPath / regex / dom 之一',
        sourceId: id,
      );
    }

    final fieldsRaw = _optionalObject(raw, 'fields', sourceId: id);
    if (fieldsRaw == null) {
      throw SourceIssue.parse('search 缺少 fields', sourceId: id);
    }
    final fields = _parseFields(
      fieldsRaw,
      id,
      context: 'search.fields',
      forceIdTitleRequired: true,
    );

    final extraFieldsRaw = _optionalObject(raw, 'extraFields', sourceId: id);
    final extraFields = extraFieldsRaw == null
        ? const <String, FieldRule>{}
        : _parseFields(extraFieldsRaw, id, context: 'search.extraFields');

    final filterRaw = _optionalObject(raw, 'filter', sourceId: id);
    FilterSpec? filter;
    if (filterRaw != null) {
      final filterPath = _stringValue(filterRaw['path']);
      if (filterPath == null || filterPath.isEmpty) {
        throw SourceIssue.parse('search.filter 缺少 path', sourceId: id);
      }
      filter = FilterSpec(
        path: filterPath,
        startsWith: _stringValue(filterRaw['startsWith']),
        contains: _stringValue(filterRaw['contains']),
        notContains: _stringValue(filterRaw['notContains']),
        equals: _stringValue(filterRaw['equals']),
      );
    }

    final fallbacksRaw = raw['fallbacks'];
    final fallbacks = <FallbackSpec>[];
    if (fallbacksRaw != null) {
      if (fallbacksRaw is! List<Object?>) {
        throw SourceIssue.parse('search.fallbacks 必须是数组', sourceId: id);
      }
      for (final item in fallbacksRaw) {
        final obj = _asMap(item);
        if (obj == null) {
          throw SourceIssue.parse('search.fallbacks 每项必须是对象', sourceId: id);
        }
        fallbacks.add(
          FallbackSpec(
            params: _stringMap(
              obj['params'],
              context: 'search.fallbacks.params',
              sourceId: id,
            ),
            body: _stringMap(
              obj['body'],
              context: 'search.fallbacks.body',
              sourceId: id,
            ),
            min: _intValue(obj['min']),
          ),
        );
      }
    }

    final signRaw = _optionalObject(raw, 'sign', sourceId: id);
    final sign = signRaw == null ? null : _parseSign(signRaw, id, 'search.sign');
    final retryTimesRaw = _intValue(raw['retryTimes']) ?? 0;

    return SearchSpec(
      url: url,
      method: method,
      headers: headers,
      params: params,
      body: body,
      contentType: contentType,
      raw: rawFlag,
      limit: limit,
      coverBase: coverBase,
      listPath: listPath,
      regex: regexSpec,
      dom: domSpec,
      fields: fields,
      sign: sign,
      extraFields: extraFields,
      emptyOn: _intSet(raw['emptyOn'], context: 'search.emptyOn', sourceId: id),
      retryOn: _intSet(raw['retryOn'], context: 'search.retryOn', sourceId: id),
      retryTimes: retryTimesRaw < 0 ? 0 : retryTimesRaw,
      retryDelayMs: _intValue(raw['retryDelayMs']) ?? 1000,
      filter: filter,
      fallbacks: fallbacks,
      retryFirstWord: _boolValue(raw['retryFirstWord']) ?? false,
      via: via,
    );
  }

  static Map<String, FieldRule> _parseFields(
    Map<String, dynamic> raw,
    String id, {
    required String context,
    bool forceIdTitleRequired = false,
  }) {
    final result = <String, FieldRule>{};
    for (final entry in raw.entries) {
      final force = forceIdTitleRequired &&
          (entry.key == 'id' || entry.key == 'title');
      result[entry.key] = _parseFieldRule(
        entry.value,
        id,
        '$context.${entry.key}',
        forceRequired: force,
      );
    }
    return result;
  }

  static FieldRule _parseFieldRule(
    Object? value,
    String id,
    String context, {
    bool forceRequired = false,
  }) {
    if (value is String) {
      return FieldRule(path: value, required: forceRequired);
    }
    final map = _asMap(value);
    if (map == null) {
      throw SourceIssue.parse('$context 必须是字符串或对象', sourceId: id);
    }
    final pattern = _stringValue(map['pattern']) ?? _stringValue(map['regex']);
    final requiredValue = _boolValue(map['required']) ?? false;
    return FieldRule(
      path: _stringValue(map['path']),
      group: _intValue(map['group']),
      selector: _stringValue(map['selector']),
      attr: _stringValue(map['attr']),
      pattern: pattern,
      join: _stringValue(map['join']),
      prefix: _stringValue(map['prefix']) ?? '',
      suffix: _stringValue(map['suffix']) ?? '',
      trim: _boolValue(map['trim']) ?? true,
      stripTags: _boolValue(map['stripTags']) ?? false,
      before: _stringValue(map['before']),
      replace: _replaceList(
        map['replace'],
        context: '$context.replace',
        sourceId: id,
      ),
      required: forceRequired || requiredValue,
      unit: _stringValue(map['unit']) ?? 'sec',
      fixed: _stringValue(map['fixed']),
      defaultValue: _stringValue(map['default']),
      decode: _stringValue(map['decode']),
      thenPattern: _stringValue(map['thenPattern']),
      thenPath: _stringValue(map['thenPath']),
    );
  }

  static StepSpec _parseStep(
    Map<String, dynamic> raw,
    String id,
    String context,
  ) {
    final url = _stringValue(raw['url']);
    if (url == null || url.isEmpty) {
      throw SourceIssue.parse('$context 缺少 url', sourceId: id);
    }
    final takeRaw = _optionalObject(raw, 'take', sourceId: id);
    final take = <String, FieldRule>{};
    if (takeRaw != null) {
      for (final entry in takeRaw.entries) {
        take[entry.key] = _parseFieldRule(
          entry.value,
          id,
          '$context.take.${entry.key}',
        );
      }
    }
    PollSpec? poll;
    final pollRaw = _optionalObject(raw, 'poll', sourceId: id);
    if (pollRaw != null) {
      final path = _stringValue(pollRaw['path']);
      final until = _stringValue(pollRaw['until']);
      if (path == null || until == null) {
        throw SourceIssue.parse('$context.poll 缺少 path 或 until', sourceId: id);
      }
      poll = PollSpec(
        path: path,
        until: until,
        times: _intValue(pollRaw['times']) ?? 6,
        delayMs: _intValue(pollRaw['delayMs']) ?? 800,
      );
    }
    String? bodyJson;
    final bodyJsonRaw = raw['bodyJson'];
    if (bodyJsonRaw != null) {
      if (bodyJsonRaw is String) {
        bodyJson = bodyJsonRaw;
      } else if (bodyJsonRaw is Map<Object?, Object?> ||
          bodyJsonRaw is List<Object?>) {
        bodyJson = jsonEncode(bodyJsonRaw);
      } else {
        throw SourceIssue.parse('$context.bodyJson 必须是字符串或对象', sourceId: id);
      }
    }
    return StepSpec(
      url: url,
      method: _stringValue(raw['method']) ?? 'GET',
      headers: _stringMap(
        raw['headers'],
        context: '$context.headers',
        sourceId: id,
      ),
      params: _stringMap(raw['params'], context: '$context.params', sourceId: id),
      body: _stringMap(raw['body'], context: '$context.body', sourceId: id),
      bodyJson: bodyJson,
      contentType: _stringValue(raw['contentType']),
      raw: _boolValue(raw['raw']) ?? false,
      take: take,
      poll: poll,
      alt: _stringList(raw['alt'], context: '$context.alt', sourceId: id),
      altBodies: _stringList(
        raw['altBodies'],
        context: '$context.altBodies',
        sourceId: id,
      ),
      urlPath: _stringValue(raw['urlPath']),
    );
  }

  static StreamSpec _parseStream(Map<String, dynamic> raw, String id) {
    if (raw.containsKey('flow')) {
      throw SourceIssue.unsupported('$id 的 stream.flow 暂未实现', sourceId: id);
    }

    final playHeadersRaw = _optionalObject(raw, 'playHeaders', sourceId: id);
    final playHeaders = playHeadersRaw == null
        ? null
        : _stringMap(
            playHeadersRaw,
            context: 'stream.playHeaders',
            sourceId: id,
          );

    final playHeadersOff = <String, List<String>>{};
    final offRaw = _optionalObject(raw, 'playHeadersOff', sourceId: id);
    if (offRaw != null) {
      for (final entry in offRaw.entries) {
        final value = entry.value;
        final names = <String>[];
        if (value is List<Object?>) {
          for (final item in value) {
            final name = _stringValue(item);
            if (name != null) {
              names.add(name);
            }
          }
        } else {
          final name = _stringValue(value);
          if (name != null) {
            names.add(name);
          }
        }
        if (names.isNotEmpty) {
          playHeadersOff[entry.key] = names;
        }
      }
    }

    List<String>? matchPatterns;
    final matchRaw = raw['match'];
    if (matchRaw != null) {
      if (matchRaw is String) {
        matchPatterns = [matchRaw];
      } else if (matchRaw is List<Object?>) {
        matchPatterns = _stringList(
          matchRaw,
          context: 'stream.match',
          sourceId: id,
        );
      } else {
        throw SourceIssue.parse('stream.match 必须是字符串或数组', sourceId: id);
      }
    }

    final qualityBy = <QualityRule>[];
    final qualityByRaw = raw['qualityBy'];
    if (qualityByRaw != null) {
      if (qualityByRaw is! List<Object?>) {
        throw SourceIssue.parse('stream.qualityBy 必须是数组', sourceId: id);
      }
      for (final item in qualityByRaw) {
        final obj = _asMap(item);
        if (obj == null) {
          throw SourceIssue.parse('stream.qualityBy 每项必须是对象', sourceId: id);
        }
        final path = _stringValue(obj['path']);
        final qualityText = _stringValue(obj['quality']);
        final quality = Quality.tryParse(qualityText);
        if (path == null || path.isEmpty || quality == null) {
          throw SourceIssue.parse(
            'stream.qualityBy 需要 path 和合法 quality',
            sourceId: id,
          );
        }
        qualityBy.add(
          QualityRule(
            path: path,
            quality: quality,
            min: _doubleValue(obj['min']),
            equals: _stringValue(obj['equals']),
            contains: _stringValue(obj['contains']),
          ),
        );
      }
    }

    final tiers = <TierSpec>[];
    final tiersRaw = raw['tiers'];
    if (tiersRaw != null) {
      if (tiersRaw is! List<Object?>) {
        throw SourceIssue.parse('stream.tiers 必须是数组', sourceId: id);
      }
      for (final item in tiersRaw) {
        final obj = _asMap(item);
        if (obj == null) {
          throw SourceIssue.parse('stream.tiers 每项必须是对象', sourceId: id);
        }
        tiers.add(
          TierSpec(
            params: _stringMap(
              obj['params'],
              context: 'stream.tiers.params',
              sourceId: id,
            ),
            quality: _stringValue(obj['quality']),
            format: _stringValue(obj['format']),
            urlPath: _stringValue(obj['urlPath']),
            sizeFrom: _stringValue(obj['sizeFrom']),
            formatFrom: _stringValue(obj['formatFrom']),
          ),
        );
      }
    }

    final prepareRaw = _optionalObject(raw, 'prepare', sourceId: id);
    final signRaw = _optionalObject(raw, 'sign', sourceId: id);

    LiveSpec? live;
    final liveRaw = _optionalObject(raw, 'live', sourceId: id);
    if (liveRaw != null) {
      final url = _stringValue(liveRaw['url']);
      if (url == null || url.isEmpty) {
        throw SourceIssue.parse('stream.live 缺少 url', sourceId: id);
      }
      live = LiveSpec(
        url: url,
        prefix: _stringValue(liveRaw['prefix']) ?? 'live:',
        quality: _stringValue(liveRaw['quality']) ?? 'STANDARD',
        format: _stringValue(liveRaw['format']) ?? 'mp3',
        headers: _stringMap(
          liveRaw['headers'],
          context: 'stream.live.headers',
          sourceId: id,
        ),
      );
    }

    return StreamSpec(
      direct: _stringValue(raw['direct']),
      quality: _stringValue(raw['quality']) ?? 'EXHIGH',
      format: _stringValue(raw['format']) ?? 'mp3',
      headers: _stringMap(
        raw['headers'],
        context: 'stream.headers',
        sourceId: id,
      ),
      playHeaders: playHeaders,
      playHeadersOff: playHeadersOff,
      params: _stringMap(raw['params'], context: 'stream.params', sourceId: id),
      body: _stringMap(raw['body'], context: 'stream.body', sourceId: id),
      contentType: _stringValue(raw['contentType']),
      url: _stringValue(raw['url']),
      method: _stringValue(raw['method']) ?? 'GET',
      raw: _boolValue(raw['raw']) ?? false,
      urlPath: _stringValue(raw['urlPath']),
      matchPatterns: matchPatterns,
      join: _stringValue(raw['join']) ?? '',
      replace: _replaceList(
        raw['replace'],
        context: 'stream.replace',
        sourceId: id,
      ),
      formatFromUrl: _boolValue(raw['formatFromUrl']) ?? false,
      qualityFromUrl: _boolValue(raw['qualityFromUrl']) ?? false,
      formatFrom: _stringValue(raw['formatFrom']),
      sizeFrom: _stringValue(raw['sizeFrom']),
      qualityBy: qualityBy,
      tiers: tiers,
      tryAllTiers: _boolValue(raw['tryAllTiers']) ?? false,
      prepare: prepareRaw == null
          ? null
          : _parseStep(prepareRaw, id, 'stream.prepare'),
      follow: _boolValue(raw['follow']) ?? false,
      followNotHost: _stringValue(raw['followNotHost']),
      probe: _boolValue(raw['probe']) ?? false,
      sign: signRaw == null ? null : _parseSign(signRaw, id, 'stream.sign'),
      live: live,
    );
  }

  static LyricSpec _parseLyric(Map<String, dynamic> raw, String id) {
    LyricSearchSpec? search;
    final searchRaw = _optionalObject(raw, 'search', sourceId: id);
    if (searchRaw != null) {
      final url = _stringValue(searchRaw['url']);
      final idPath = _stringValue(searchRaw['idPath']);
      final keyPath = _stringValue(searchRaw['keyPath']);
      if (url == null || url.isEmpty) {
        throw SourceIssue.parse('lyric.search 缺少 url', sourceId: id);
      }
      if (idPath == null || idPath.isEmpty || keyPath == null || keyPath.isEmpty) {
        throw SourceIssue.parse('lyric.search 缺少 idPath 或 keyPath', sourceId: id);
      }
      search = LyricSearchSpec(
        url: url,
        method: _stringValue(searchRaw['method']) ?? 'GET',
        headers: _stringMap(
          searchRaw['headers'],
          context: 'lyric.search.headers',
          sourceId: id,
        ),
        params: _stringMap(
          searchRaw['params'],
          context: 'lyric.search.params',
          sourceId: id,
        ),
        body: _stringMap(
          searchRaw['body'],
          context: 'lyric.search.body',
          sourceId: id,
        ),
        contentType: _stringValue(searchRaw['contentType']),
        listPath: _stringValue(searchRaw['listPath']),
        idPath: idPath,
        keyPath: keyPath,
      );
    }

    LyricDownloadSpec? download;
    final downloadRaw = _optionalObject(raw, 'download', sourceId: id);
    if (downloadRaw != null) {
      final url = _stringValue(downloadRaw['url']);
      if (url == null || url.isEmpty) {
        throw SourceIssue.parse('lyric.download 缺少 url', sourceId: id);
      }
      download = LyricDownloadSpec(
        url: url,
        method: _stringValue(downloadRaw['method']) ?? 'GET',
        headers: _stringMap(
          downloadRaw['headers'],
          context: 'lyric.download.headers',
          sourceId: id,
        ),
        params: _stringMap(
          downloadRaw['params'],
          context: 'lyric.download.params',
          sourceId: id,
        ),
        body: _stringMap(
          downloadRaw['body'],
          context: 'lyric.download.body',
          sourceId: id,
        ),
        contentType: _stringValue(downloadRaw['contentType']),
        contentPath: _stringValue(downloadRaw['contentPath']) ?? 'content',
        base64: _boolValue(downloadRaw['base64']) ?? false,
        mustContain: _stringValue(downloadRaw['mustContain']) ?? '[0',
        selector: _stringValue(downloadRaw['selector']),
      );
    }

    if (search == null && download == null) {
      throw SourceIssue.parse('lyric 至少需要 search 或 download', sourceId: id);
    }
    return LyricSpec(search: search, download: download);
  }

  static BootSpec _parseBoot(Map<String, dynamic> raw, String id) {
    final header = _stringMap(
      raw['header'],
      context: 'boot.header',
      sourceId: id,
    );
    final cookieVar = _stringValue(raw['cookie']);
    final nestedStep = _optionalObject(raw, 'step', sourceId: id);
    final step = _parseStep(
      nestedStep ?? raw,
      id,
      nestedStep == null ? 'boot' : 'boot.step',
    );
    return BootSpec(step: step, cookieVar: cookieVar, header: header);
  }

  static SignSpec _parseSign(
    Map<String, dynamic> raw,
    String id,
    String context,
  ) {
    final kind = _stringValue(raw['kind']);
    if (kind != null && kind != 'wbi') {
      throw SourceIssue.parse(
        '$context 的 sign.kind 只认 [wbi]，写的是「$kind」',
        sourceId: id,
      );
    }
    final param = _stringValue(raw['param']) ?? 'sign';
    final algo = _stringValue(raw['algo']) ?? 'md5';
    if (kind == null && !const ['md5', 'sha1', 'sha256'].contains(algo)) {
      throw SourceIssue.parse('$context 的 sign.algo 不支持：$algo', sourceId: id);
    }
    final input = _stringValue(raw['input']) ?? r'${paramsSorted}';
    final selfTestRaw = _optionalObject(raw, 'selfTest', sourceId: id);
    SignSelfTest? selfTest;
    if (selfTestRaw != null) {
      final paramsRaw = _optionalObject(selfTestRaw, 'params', sourceId: id);
      final expect = _stringValue(selfTestRaw['expect']);
      if (paramsRaw == null || expect == null) {
        throw SourceIssue.parse(
          '$context 的 sign.selfTest 缺少 params 或 expect',
          sourceId: id,
        );
      }
      selfTest = SignSelfTest(
        params: _stringMap(
          paramsRaw,
          context: '$context.selfTest.params',
          sourceId: id,
        ),
        path: _stringValue(selfTestRaw['path']) ?? '/',
        expect: expect,
      );
    }
    final spec = SignSpec(
      kind: kind,
      param: param,
      algo: algo,
      input: input,
      salt: _stringValue(raw['salt']) ?? '',
      saltFirst: _boolValue(raw['saltFirst']) ?? false,
      strip: _stringValue(raw['strip']),
      charSort: _boolValue(raw['charSort']) ?? false,
      upper: _boolValue(raw['upper']) ?? false,
      add: _stringMap(raw['add'], context: '$context.add', sourceId: id),
      selfTest: selfTest,
    );
    if (kind == null) {
      if (selfTest == null) {
        throw SourceIssue.parse('$context 的 sign 缺少 selfTest，拒绝装载', sourceId: id);
      }
      final actual = Signs.selfTestDigest(spec: spec, selfTest: selfTest);
      if (actual.toLowerCase() != selfTest.expect.toLowerCase()) {
        throw SourceIssue.parse(
          '$id 的 sign 自检不通过：期望 ${selfTest.expect}，'
          '实算 $actual（input=${spec.input} algo=${spec.algo}）',
          sourceId: id,
        );
      }
    }
    return spec;
  }
}
