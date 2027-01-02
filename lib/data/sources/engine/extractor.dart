import 'dart:convert';

import 'package:html/dom.dart' show Document, Element;
import 'package:html/parser.dart' as html_parser;

import '../../../core/errors/source_issue.dart';
import '../../../core/logging/redacting_logger.dart';
import 'field_processor.dart';
import 'json_path.dart';
import 'source_config.dart';

sealed class ExtractedRow {
  const ExtractedRow();
}

class JsonRow extends ExtractedRow {
  const JsonRow(this.value);

  final Object? value;
}

class RegexRow extends ExtractedRow {
  const RegexRow(this.match, this.block);

  final RegExpMatch match;
  final String block;
}

class DomRow extends ExtractedRow {
  const DomRow(this.element);

  final Element element;
}

class RowExtractor {
  const RowExtractor._();

  static List<ExtractedRow> extract(
    SearchSpec spec,
    String body, {
    required String sourceId,
  }) {
    if (spec.regex != null) {
      return _extractRegex(spec.regex!, body, sourceId);
    }
    if (spec.dom != null) {
      return _extractDom(spec.dom!, body, sourceId);
    }
    if (spec.listPath != null) {
      return _extractJson(spec.listPath!, body, sourceId);
    }
    throw SourceIssue.parse(
      'search 必须给 listPath / regex / dom 之一',
      sourceId: sourceId,
    );
  }

  static List<ExtractedRow> _extractJson(
    String listPath,
    String body,
    String sourceId,
  ) {
    if (body.trim().isEmpty) {
      throw SourceIssue.parse('$sourceId 返回了空 body', sourceId: sourceId);
    }
    final Object? decoded = decodeJsonBody(body, sourceId: sourceId);
    final resolved =
        listPath.isEmpty ? decoded : JsonPath.resolve(decoded, listPath);
    if (resolved is List<Object?>) {
      return resolved.map(JsonRow.new).toList();
    }
    return const [];
  }

  static Object? decodeJsonBody(String body, {required String sourceId}) {
    if (body.trim().isEmpty) {
      throw SourceIssue.parse('$sourceId 返回了空 body', sourceId: sourceId);
    }
    try {
      return jsonDecode(body);
    } on FormatException catch (error) {
      throw SourceIssue.parse(
        '$sourceId 返回的 JSON 无法解析：${error.message}',
        sourceId: sourceId,
        cause: error,
      );
    }
  }

  static List<ExtractedRow> _extractRegex(
    RegexExtractSpec spec,
    String body,
    String sourceId,
  ) {
    RegExp regex;
    try {
      regex = RegExp(spec.items, dotAll: spec.dotall, multiLine: spec.multiline);
    } catch (error) {
      throw SourceIssue.parse(
        '$sourceId 的 regex.items 写错了：$error',
        sourceId: sourceId,
        cause: error,
      );
    }
    return regex
        .allMatches(body)
        .map((match) => RegexRow(match, match.group(0) ?? ''))
        .toList();
  }

  static List<ExtractedRow> _extractDom(
    DomExtractSpec spec,
    String body,
    String sourceId,
  ) {
    Document document;
    List<Element> elements;
    try {
      document = html_parser.parse(body);
      elements = document.querySelectorAll(spec.items);
    } catch (error) {
      throw SourceIssue.parse(
        '$sourceId 的 dom.items 写错了：$error',
        sourceId: sourceId,
        cause: error,
      );
    }
    return elements.map(DomRow.new).toList();
  }

  static List<ExtractedRow> applyFilter(
    List<ExtractedRow> rows,
    FilterSpec? filter, {
    required bool isJson,
    RedactingLogger? logger,
  }) {
    if (filter == null || !isJson) {
      return rows;
    }
    final total = rows.length;
    final kept = <ExtractedRow>[];
    for (final row in rows) {
      if (row is! JsonRow) {
        continue;
      }
      final value = JsonPath.resolve(row.value, filter.path);
      if (value == null) {
        continue;
      }
      final text = FieldProcessor.scalarToString(value);
      if (text == null) {
        continue;
      }
      if (filter.startsWith != null && !text.startsWith(filter.startsWith!)) {
        continue;
      }
      if (filter.contains != null && !text.contains(filter.contains!)) {
        continue;
      }
      if (filter.notContains != null && text.contains(filter.notContains!)) {
        continue;
      }
      if (filter.equals != null && text != filter.equals) {
        continue;
      }
      kept.add(row);
    }
    logger?.info('source', '过滤 ${filter.path} -> ${kept.length}/$total 条');
    if (kept.isEmpty && total > 0) {
      logger?.warning('source', '过滤 ${filter.path} 后没有剩余条目（共 $total 条）');
    }
    return kept;
  }

  static String? extractRaw(FieldRule rule, ExtractedRow row) {
    if (row is JsonRow) {
      final path = rule.path;
      if (path == null) {
        return null;
      }
      for (final candidate in path.split('|')) {
        final trimmed = candidate.trim();
        if (trimmed.isEmpty) {
          continue;
        }
        final resolved = JsonPath.resolve(row.value, trimmed);
        final text = _jsonValueToText(resolved, rule.join);
        if (text != null && text.isNotEmpty) {
          return text;
        }
      }
      return null;
    }
    if (row is RegexRow) {
      final group = rule.group;
      if (group != null) {
        if (group >= 0 && group <= row.match.groupCount) {
          return row.match.group(group);
        }
        return null;
      }
      return row.block;
    }
    if (row is DomRow) {
      return _selectDom(row.element, rule.selector, rule.attr);
    }
    return null;
  }

  static String? _jsonValueToText(Object? resolved, String? join) {
    if (resolved == null) {
      return null;
    }
    if (resolved is List<Object?>) {
      if (resolved.isEmpty) {
        return null;
      }
      if (join != null && join.isNotEmpty) {
        return resolved
            .map((item) => FieldProcessor.scalarToString(item) ?? '')
            .join(join);
      }
      return FieldProcessor.scalarToString(resolved.first);
    }
    return FieldProcessor.scalarToString(resolved);
  }

  static String? _selectDom(
    Element root,
    String? selector,
    String? attr,
  ) {
    Element? target;
    if (selector != null && selector.trim().isNotEmpty) {
      for (final candidate in selector.split('|')) {
        final trimmed = candidate.trim();
        if (trimmed.isEmpty) {
          continue;
        }
        try {
          target = root.querySelector(trimmed);
        } catch (_) {
          target = null;
        }
        if (target != null) {
          break;
        }
      }
    } else {
      target = root;
    }
    if (target == null) {
      return null;
    }
    if (attr != null) {
      return target.attributes[attr.toLowerCase()] ?? target.attributes[attr];
    }
    return target.text;
  }

  static String? extractFromResponse({
    required String body,
    required FieldRule rule,
    required Map<String, String> variables,
    String? sourceId,
  }) {
    return FieldProcessor.extractFromResponse(
      body: body,
      rule: rule,
      variables: variables,
      sourceId: sourceId,
    );
  }
}
