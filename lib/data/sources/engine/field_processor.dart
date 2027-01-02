import 'dart:convert';

import 'package:html/dom.dart' show Document, Element;
import 'package:html/parser.dart' as html_parser;

import '../../../core/errors/source_issue.dart';
import 'json_path.dart';
import 'source_config.dart';
import 'template.dart';

String? decodeBase64Lenient(String input) {
  var normalized = input.replaceAll(RegExp(r'\s+'), '');
  if (normalized.isEmpty) {
    return '';
  }
  normalized = normalized.replaceAll('-', '+').replaceAll('_', '/');
  normalized = normalized.replaceAll(RegExp(r'[^A-Za-z0-9+/=]'), '');
  if (normalized.isEmpty) {
    return null;
  }
  final remainder = normalized.length % 4;
  if (remainder == 1) {
    return null;
  }
  if (remainder > 0) {
    normalized = normalized.padRight(normalized.length + (4 - remainder), '=');
  }
  try {
    final bytes = base64.decode(normalized);
    return utf8.decode(bytes, allowMalformed: true);
  } on FormatException {
    return null;
  }
}

String decodeHtmlEntities(String input) {
  if (!input.contains('&')) {
    return input;
  }
  var output = input
      .replaceAll('&quot;', '"')
      .replaceAll('&#39;', "'")
      .replaceAll('&nbsp;', ' ')
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>')
      .replaceAll('&amp;', '&');
  output = output.replaceAllMapped(RegExp(r'&#x([0-9a-fA-F]+);'), (match) {
    final code = int.tryParse(match.group(1) ?? '', radix: 16);
    return code == null ? match.group(0) ?? '' : String.fromCharCode(code);
  });
  output = output.replaceAllMapped(RegExp(r'&#([0-9]+);'), (match) {
    final code = int.tryParse(match.group(1) ?? '');
    return code == null ? match.group(0) ?? '' : String.fromCharCode(code);
  });
  return output;
}

class FieldProcessor {
  const FieldProcessor._();

  static String? scalarToString(Object? value) {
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

  static RegExp compileRegex(
    String pattern,
    String sourceId, {
    bool dotAll = false,
    bool multiLine = false,
  }) {
    try {
      return RegExp(pattern, dotAll: dotAll, multiLine: multiLine);
    } catch (error) {
      throw SourceIssue.parse(
        '$sourceId 的正则写错了：$pattern（$error）',
        sourceId: sourceId,
        cause: error,
      );
    }
  }

  static String? clean(
    String? raw,
    FieldRule rule, {
    required Map<String, String> variables,
    String? sourceId,
    bool patternAlreadyApplied = false,
  }) {
    final String? initial = rule.fixed != null
        ? fillTemplate(rule.fixed!, variables, sourceId: sourceId)
        : raw;
    if (initial == null) {
      return null;
    }
    var text = initial;

    if (!patternAlreadyApplied && rule.pattern != null) {
      final regex = compileRegex(
        rule.pattern!,
        sourceId ?? '字段',
        dotAll: true,
        multiLine: true,
      );
      final match = regex.firstMatch(text);
      if (match == null) {
        return null;
      }
      final captured = match.groupCount >= 1 ? match.group(1) : null;
      if (captured == null) {
        return null;
      }
      text = captured;
    }

    if (rule.stripTags) {
      text = text.replaceAll(RegExp(r'<[^>]+>'), '');
    }

    if (text.contains('&')) {
      text = decodeHtmlEntities(text);
    }

    final before = rule.before;
    if (before != null && before.isNotEmpty) {
      final index = text.indexOf(before);
      if (index >= 0) {
        text = text.substring(0, index);
      }
    }

    for (final pair in rule.replace) {
      if (pair.$1.isNotEmpty) {
        text = text.replaceAll(pair.$1, pair.$2);
      }
    }

    if (rule.decode == 'base64') {
      final decoded = decodeBase64Lenient(text);
      if (decoded == null) {
        return null;
      }
      text = decoded;
    }

    if (rule.thenPattern != null) {
      final regex = compileRegex(
        rule.thenPattern!,
        sourceId ?? '字段',
        dotAll: true,
        multiLine: true,
      );
      final match = regex.firstMatch(text);
      if (match == null) {
        return null;
      }
      final captured = match.groupCount >= 1 ? match.group(1) : null;
      if (captured == null) {
        return null;
      }
      text = captured;
    }

    if (rule.trim) {
      text = text.trim();
    }
    if (text.isEmpty) {
      return null;
    }
    return '${rule.prefix}$text${rule.suffix}';
  }

  static String? process(
    String? raw,
    FieldRule rule, {
    required Map<String, String> variables,
    String? sourceId,
    bool patternAlreadyApplied = false,
  }) {
    final cleaned = clean(
      raw,
      rule,
      variables: variables,
      sourceId: sourceId,
      patternAlreadyApplied: patternAlreadyApplied,
    );
    if (cleaned != null && cleaned.isNotEmpty) {
      return cleaned;
    }
    final defaultValue = rule.defaultValue;
    if (defaultValue != null && defaultValue.isNotEmpty) {
      return defaultValue;
    }
    if (rule.required) {
      return null;
    }
    return '';
  }

  static String? applyThenPath(String? raw, String path, {String? sourceId}) {
    if (raw == null) {
      return null;
    }
    final normalized = raw.replaceAll(r'\u0022', '"');
    Object? decoded;
    try {
      decoded = jsonDecode(normalized);
    } catch (_) {
      return null;
    }
    for (final candidate in path.split('|')) {
      final trimmed = candidate.trim();
      if (trimmed.isEmpty) {
        continue;
      }
      final resolved = JsonPath.resolve(decoded, trimmed);
      final text = scalarToString(resolved);
      if (text != null && text.isNotEmpty) {
        return text;
      }
    }
    return null;
  }

  static String? extractFromResponse({
    required String body,
    required FieldRule rule,
    required Map<String, String> variables,
    String? sourceId,
  }) {
    if (rule.fixed != null) {
      return process(null, rule, variables: variables, sourceId: sourceId);
    }
    String? raw;
    var patternConsumed = false;
    if (rule.pattern != null) {
      patternConsumed = true;
      final regex = compileRegex(
        rule.pattern!,
        sourceId ?? '字段',
        dotAll: true,
        multiLine: true,
      );
      final match = regex.firstMatch(body);
      if (match != null) {
        final group = rule.group ?? 1;
        if (group >= 0 && group <= match.groupCount) {
          raw = match.group(group);
        }
      }
    } else if (rule.selector != null) {
      raw = _selectFromHtml(body, rule.selector!, rule.attr);
    } else if (rule.path != null) {
      Object? root;
      try {
        root = jsonDecode(body);
      } catch (_) {
        root = null;
      }
      if (root != null) {
        for (final candidate in rule.path!.split('|')) {
          final trimmed = candidate.trim();
          if (trimmed.isEmpty) {
            continue;
          }
          final text = scalarToString(JsonPath.resolve(root, trimmed));
          if (text != null && text.isNotEmpty) {
            raw = text;
            break;
          }
        }
      }
    }
    if (raw != null && rule.thenPath != null) {
      raw = applyThenPath(raw, rule.thenPath!, sourceId: sourceId);
    }
    return process(
      raw,
      rule,
      variables: variables,
      sourceId: sourceId,
      patternAlreadyApplied: patternConsumed,
    );
  }

  static String? _selectFromHtml(String body, String selector, String? attr) {
    Document document;
    try {
      document = html_parser.parse(body);
    } catch (_) {
      return null;
    }
    for (final candidate in selector.split('|')) {
      final trimmed = candidate.trim();
      if (trimmed.isEmpty) {
        continue;
      }
      Element? element;
      try {
        element = document.querySelector(trimmed);
      } catch (_) {
        element = null;
      }
      if (element == null) {
        continue;
      }
      if (attr != null) {
        final value =
            element.attributes[attr.toLowerCase()] ?? element.attributes[attr];
        final text = scalarToString(value);
        if (text != null) {
          return text;
        }
        return null;
      }
      return element.text;
    }
    return null;
  }

  static int parseDurationMs(String value, String unit) {
    final trimmed = value.trim();
    if (trimmed.isEmpty) {
      return 0;
    }
    if (unit == 'ms') {
      return double.tryParse(trimmed)?.toInt() ?? 0;
    }
    if (unit == 'mmss') {
      final parts = trimmed.split(':');
      if (parts.length > 3) {
        return 0;
      }
      final numbers = <double>[];
      for (final part in parts) {
        final parsed = double.tryParse(part.trim());
        if (parsed == null) {
          return 0;
        }
        numbers.add(parsed);
      }
      double totalSeconds;
      if (numbers.length == 3) {
        totalSeconds =
            numbers[0] * 3600 + numbers[1] * 60 + numbers[2];
      } else if (numbers.length == 2) {
        totalSeconds = numbers[0] * 60 + numbers[1];
      } else {
        totalSeconds = numbers[0];
      }
      return (totalSeconds * 1000).toInt();
    }
    return ((double.tryParse(trimmed) ?? 0) * 1000).toInt();
  }

  static bool parsePaid(String? value) {
    if (value == null) {
      return false;
    }
    final lower = value.trim().toLowerCase();
    return lower == '1' || lower == 'true';
  }

  static String applyCoverBase(String cover, String? coverBase) {
    if (cover.isEmpty ||
        cover.startsWith('http') ||
        coverBase == null ||
        coverBase.isEmpty) {
      return cover;
    }
    final base = coverBase.replaceAll(RegExp(r'/+$'), '');
    final path = cover.replaceAll(RegExp(r'^/+'), '');
    return '$base/$path';
  }

  static int parseSizeBytes(String? raw) {
    if (raw == null) {
      return 0;
    }
    var text = raw.trim().replaceAll(',', '');
    if (text.isEmpty) {
      return 0;
    }
    final directInt = int.tryParse(text);
    if (directInt != null) {
      return directInt;
    }
    final directDouble = double.tryParse(text);
    if (directDouble != null) {
      return directDouble.toInt();
    }
    text = text.replaceAll(RegExp(r'\s+'), '');
    final match = RegExp(r'^([0-9]+(?:\.[0-9]+)?)([A-Za-z]+)$').firstMatch(text);
    if (match == null) {
      return 0;
    }
    final number = double.tryParse(match.group(1) ?? '');
    if (number == null) {
      return 0;
    }
    final unit = (match.group(2) ?? '').toLowerCase();
    const multipliers = <String, double>{
      'b': 1,
      'k': 1024,
      'kb': 1024,
      'm': 1024 * 1024,
      'mb': 1024 * 1024,
      'g': 1024 * 1024 * 1024,
      'gb': 1024 * 1024 * 1024,
      'tb': 1024 * 1024 * 1024 * 1024,
    };
    final multiplier = multipliers[unit];
    if (multiplier == null) {
      return 0;
    }
    return (number * multiplier).toInt();
  }
}
