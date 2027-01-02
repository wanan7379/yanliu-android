import 'dart:convert';
import 'dart:math';

import 'package:crypto/crypto.dart';

import '../../../core/errors/source_issue.dart';
import '../../../core/network/cookie_jar.dart';
import '../../../domain/entities/song.dart';
import 'source_config.dart';

final RegExp _templatePattern = RegExp(r'\$\{([^}]*)\}');

String fillTemplate(
  String input,
  Map<String, String> variables, {
  String? sourceId,
}) {
  if (!input.contains(r'${')) {
    return input;
  }
  return input.replaceAllMapped(_templatePattern, (match) {
    final inner = match.group(1) ?? '';
    final colon = inner.indexOf(':');
    final name = colon >= 0 ? inner.substring(0, colon) : inner;
    final modifier = colon >= 0 ? inner.substring(colon + 1) : null;
    final value = variables[name];
    if (value == null) {
      final owner = sourceId == null ? '配置' : '$sourceId 的配置';
      throw SourceIssue.parse(
        '$owner引用了没定义的变量 \${$name}',
        sourceId: sourceId,
      );
    }
    if (modifier == null) {
      return value;
    }
    switch (modifier) {
      case 'path':
        return Uri.encodeComponent(value);
      case 'q':
        return Uri.encodeQueryComponent(value);
      default:
        final owner = sourceId == null ? '配置' : '$sourceId 的配置';
        throw SourceIssue.parse(
          '$owner使用了未知模板修饰符 \${$name:$modifier}',
          sourceId: sourceId,
        );
    }
  });
}

Map<String, String> fillTemplatedMap(
  Map<String, String> input,
  Map<String, String> variables, {
  String? sourceId,
}) {
  final result = <String, String>{};
  for (final entry in input.entries) {
    result[entry.key] = fillTemplate(entry.value, variables, sourceId: sourceId);
  }
  return result;
}

class SourceVariables {
  SourceVariables({
    required this.config,
    this.cookieJar,
    DateTime Function()? clock,
    Random? random,
    String Function()? uuidGenerator,
  }) : _clock = clock ?? DateTime.now,
       _random = random ?? Random(),
       _uuidGenerator = uuidGenerator ?? _defaultUuid;

  final SourceConfig config;
  final SourceCookieJar? cookieJar;
  final DateTime Function() _clock;
  final Random _random;
  final String Function() _uuidGenerator;
  final Map<String, String> _constants = {};

  Map<String, String> searchVariables({
    required String keyword,
    required int page,
    required int size,
    Map<String, String> extra = const {},
  }) {
    final now = _clock();
    return _build(
      {
        'keyword': keyword,
        'page': '$page',
        'page1': '${page + 1}',
        'offset': '${page * size}',
        'size': '$size',
        ..._timeVariables(now),
      },
      extra,
    );
  }

  Map<String, String> songVariables(
    Song song, {
    Map<String, String> extra = const {},
  }) {
    final now = _clock();
    final builtins = <String, String>{
      'songId': song.id,
      'title': song.title,
      'artist': song.artist,
      'durationMs': '${song.durationMs}',
      'extra': song.extra,
      ..._timeVariables(now),
    };
    if (song.extra.startsWith('{')) {
      try {
        final decoded = jsonDecode(song.extra);
        if (decoded is Map<String, dynamic>) {
          for (final entry in decoded.entries) {
            final value = entry.value;
            if (value == null || value is Map || value is List) {
              continue;
            }
            builtins['extra.${entry.key}'] = value.toString();
          }
        }
      } catch (_) {
        // Non-JSON extra is kept as a plain string variable.
      }
    }
    return _build(builtins, extra);
  }

  Map<String, String> bootVariables({Map<String, String> extra = const {}}) {
    final now = _clock();
    return _build(_timeVariables(now), extra);
  }

  Map<String, String> _build(
    Map<String, String> builtins,
    Map<String, String> extra,
  ) {
    final result = <String, String>{};
    result.addAll(builtins);
    result.addAll(_customVariables());
    result.addAll(_cookieVariables());
    result.addAll(extra);
    return result;
  }

  Map<String, String> _timeVariables(DateTime now) {
    final ms = now.millisecondsSinceEpoch;
    final seconds = ms ~/ 1000;
    return {
      'ms': '$ms',
      'now': '$seconds',
      'nowSec': '$seconds',
    };
  }

  Map<String, String> _customVariables() {
    final result = <String, String>{};
    for (final entry in config.vars.entries) {
      final spec = entry.value;
      if (spec == 'uuid') {
        result[entry.key] = _constants.putIfAbsent(entry.key, _uuidGenerator);
      } else if (spec == 'md5uuid') {
        result[entry.key] = _constants.putIfAbsent(
          entry.key,
          () => md5.convert(utf8.encode(_uuidGenerator())).toString(),
        );
      } else if (spec.startsWith('rand:')) {
        final range = spec.substring(5).split('-');
        if (range.length == 2) {
          final lower = int.tryParse(range[0]) ?? 0;
          final upper = int.tryParse(range[1]) ?? lower + 1;
          if (upper > lower) {
            result[entry.key] = '${lower + _random.nextInt(upper - lower)}';
          } else {
            result[entry.key] = '$lower';
          }
        } else {
          result[entry.key] = spec;
        }
      } else {
        result[entry.key] = spec;
      }
    }
    return result;
  }

  Map<String, String> _cookieVariables() {
    final result = <String, String>{};
    for (final entry in config.cookieVars.entries) {
      final spec = entry.value;
      var value = '';
      final jar = cookieJar;
      if (jar != null) {
        final uri = Uri.parse('https://${spec.domain}/');
        final raw = jar.cookieHeaderFor(config.id, uri) ?? '';
        if (spec.pattern == null) {
          value = raw;
        } else {
          final pattern = RegExp(spec.pattern!);
          final match = pattern.firstMatch(raw);
          if (match != null && spec.group >= 0 && spec.group <= match.groupCount) {
            value = match.group(spec.group) ?? '';
          }
        }
      }
      final trimStart = spec.trimStart;
      if (trimStart != null && trimStart.isNotEmpty) {
        final chars = trimStart.split('').toSet();
        while (value.isNotEmpty && chars.contains(value[0])) {
          value = value.substring(1);
        }
      }
      if (value.isEmpty) {
        value = spec.defaultValue ?? '';
      }
      result[entry.key] = value;
    }
    return result;
  }

  static String _defaultUuid() {
    final random = Random.secure();
    final bytes = List<int>.generate(16, (_) => random.nextInt(256));
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    final hex = bytes.map((byte) => byte.toRadixString(16).padLeft(2, '0')).join();
    return '${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-'
        '${hex.substring(16, 20)}-${hex.substring(20)}';
  }
}
