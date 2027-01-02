import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';
import 'package:yanting/core/logging/redacting_logger.dart';
import 'package:yanting/data/sources/engine/extractor.dart';
import 'package:yanting/data/sources/engine/json_path.dart';
import 'package:yanting/data/sources/engine/source_config.dart';

import 'test_support.dart';

SearchSpec _jsonSpec({String listPath = 'list', FilterSpec? filter}) {
  return parseConfig({
    'id': 'demo',
    'search': {
      'url': 'https://api.demo.test/search',
      'listPath': listPath,
      'fields': {'id': 'id', 'title': 'name'},
      if (filter != null)
        'filter': {
          'path': filter.path,
          if (filter.startsWith != null) 'startsWith': filter.startsWith,
          if (filter.contains != null) 'contains': filter.contains,
          if (filter.notContains != null) 'notContains': filter.notContains,
          if (filter.equals != null) 'equals': filter.equals,
        },
    },
  }).search;
}

SearchSpec _regexSpec(
  String items, {
  bool dotall = true,
  bool multiline = true,
  String id = 'demo',
}) {
  return parseConfig({
    'id': id,
    'search': {
      'url': 'https://api.demo.test/search',
      'regex': {
        'items': items,
        'dotall': dotall,
        'multiline': multiline,
      },
      'fields': {'id': 'id', 'title': 'name'},
    },
  }).search;
}

List<ExtractedRow> _filterRows() {
  return [
    JsonRow(jsonDecode('{"type":"song","name":"A","tag":"vip"}')),
    JsonRow(jsonDecode('{"type":"song","name":"B","tag":"free"}')),
    JsonRow(jsonDecode('{"type":"album","name":"C","tag":"vip"}')),
    JsonRow(jsonDecode('{"name":"D"}')),
    JsonRow(jsonDecode('{"type":"song","name":"E"}')),
  ];
}

void main() {
  group('JsonPath', () {
    test('嵌套、下标、List 上取键与通配符', () {
      final root = jsonDecode('{"a":{"b":[{"c":1},{"c":2}]}}');
      expect(JsonPath.resolve(root, 'a.b[1].c'), 2);
      expect(JsonPath.resolve(root, 'a.b.c'), [1, 2]);
      expect(JsonPath.resolve(root, 'a.b[*].c'), [1, 2]);
      expect(JsonPath.resolve(root, 'a.b[0].c'), 1);
      expect(JsonPath.resolve(root, 'a.b[5].c'), isNull);
      expect(JsonPath.resolve(root, 'a.b[x].c'), isNull);
      expect(JsonPath.resolve(root, 'missing.c'), isNull);
      expect(JsonPath.resolve([10, 20], '[1]'), 20);
      expect(JsonPath.resolve(root, ''), root);
    });
  });

  group('RowExtractor JSON 行', () {
    test('listPath 嵌套、根数组与非 List 静默空', () {
      final spec = _jsonSpec(listPath: 'data.list');
      final rows = RowExtractor.extract(
        spec,
        '{"data":{"list":[{"id":"1","name":"A"},{"id":"2","name":"B"}]}}',
        sourceId: 'demo',
      );
      expect(rows, hasLength(2));
      expect(rows, everyElement(isA<JsonRow>()));
      final first = rows.first as JsonRow;
      final value = first.value! as Map<String, dynamic>;
      expect(value['id'], '1');

      final rootSpec = _jsonSpec(listPath: '');
      final rootRows = RowExtractor.extract(
        rootSpec,
        '[{"id":"1"},{"id":"2"}]',
        sourceId: 'demo',
      );
      expect(rootRows, hasLength(2));

      final nonListSpec = _jsonSpec(listPath: 'data.obj');
      final nonList = RowExtractor.extract(
        nonListSpec,
        '{"data":{"obj":{"id":"1"}}}',
        sourceId: 'demo',
      );
      expect(nonList, isEmpty);

      final missing = RowExtractor.extract(
        spec,
        '{"data":{}}',
        sourceId: 'demo',
      );
      expect(missing, isEmpty);
    });

    test('空 body 与非法 JSON 报 parse', () {
      final spec = _jsonSpec();
      expect(
        () => RowExtractor.extract(spec, '   ', sourceId: 'demo'),
        throwsA(
          isA<SourceIssue>()
              .having((issue) => issue.kind, 'kind', IssueKind.parse)
              .having((issue) => issue.message, 'message', contains('demo 返回了空 body')),
        ),
      );
      expect(
        () => RowExtractor.extract(spec, 'not json', sourceId: 'demo'),
        throwsA(
          isA<SourceIssue>()
              .having((issue) => issue.kind, 'kind', IssueKind.parse)
              .having(
                (issue) => issue.message,
                'message',
                contains('demo 返回的 JSON 无法解析'),
              ),
        ),
      );
    });
  });

  group('RowExtractor regex 行', () {
    test('dotall 默认跨行与显式关闭', () {
      final spec = _regexSpec(r'<item>(.*?)</item>');
      const body = '<item>a\nb</item><item>c</item>';
      final rows = RowExtractor.extract(spec, body, sourceId: 'demo');
      expect(rows, hasLength(2));
      final first = rows[0] as RegexRow;
      expect(first.block, '<item>a\nb</item>');
      expect(first.match.group(1), 'a\nb');

      final noDotall = _regexSpec(r'<item>(.*?)</item>', dotall: false);
      final rowsNoDotall = RowExtractor.extract(noDotall, body, sourceId: 'demo');
      expect(rowsNoDotall, hasLength(1));
      expect((rowsNoDotall.single as RegexRow).block, '<item>c</item>');
    });

    test('multiline 开关', () {
      const body = 'item:1\nitem:2';
      final multi = _regexSpec(r'^item:(\d+)$', multiline: true);
      expect(RowExtractor.extract(multi, body, sourceId: 'demo'), hasLength(2));
      final single = _regexSpec(r'^item:(\d+)$', multiline: false);
      expect(RowExtractor.extract(single, body, sourceId: 'demo'), isEmpty);
    });

    test('无分组匹配与非法正则报 parse', () {
      final spec = _regexSpec(r'\d+');
      final rows = RowExtractor.extract(spec, 'a1b22', sourceId: 'demo');
      expect(rows.map((row) => (row as RegexRow).block), ['1', '22']);

      const badSpec = SearchSpec(
        url: 'https://api.demo.test/search',
        regex: RegexExtractSpec(items: '['),
        fields: {},
      );
      expect(
        () => RowExtractor.extract(badSpec, 'abc', sourceId: 'demo'),
        throwsA(
          isA<SourceIssue>()
              .having((issue) => issue.kind, 'kind', IssueKind.parse)
              .having((issue) => issue.message, 'message', contains('regex.items 写错了')),
        ),
      );
    });
  });

  group('RowExtractor dom 行', () {
    test('items 选择器提取多个元素', () {
      final spec = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://api.demo.test/search',
          'dom': {'items': 'li.item'},
          'fields': {'id': 'id', 'title': 'name'},
        },
      }).search;
      const body = '<ul>'
          '<li class="item" data-id="1">A</li>'
          '<li class="other" data-id="x">X</li>'
          '<li class="item" data-id="2">B</li>'
          '</ul>';
      final rows = RowExtractor.extract(spec, body, sourceId: 'demo');
      expect(rows, hasLength(2));
      expect(rows, everyElement(isA<DomRow>()));
      final first = rows.first as DomRow;
      expect(first.element.text, 'A');
      expect(first.element.attributes['data-id'], '1');
    });
  });

  group('RowExtractor.extractRaw', () {
    test('JSON 行：路径候选、join、列表首元素与标量', () {
      final row = JsonRow(
        jsonDecode('{"id":"s1","tags":["a","b","c"],"nums":[1,2],"empty":[],"n":3,"b":true,"m":{"x":1},"items":[{"name":"a"},{"name":"b"}]}'),
      );
      expect(RowExtractor.extractRaw(const FieldRule(path: 'id'), row), 's1');
      expect(RowExtractor.extractRaw(const FieldRule(path: 'missing|id'), row), 's1');
      expect(RowExtractor.extractRaw(const FieldRule(path: 'tags'), row), 'a');
      expect(RowExtractor.extractRaw(const FieldRule(path: 'tags', join: ','), row), 'a,b,c');
      expect(RowExtractor.extractRaw(const FieldRule(path: 'nums', join: '-'), row), '1-2');
      expect(RowExtractor.extractRaw(const FieldRule(path: 'empty'), row), isNull);
      expect(RowExtractor.extractRaw(const FieldRule(path: 'n'), row), '3');
      expect(RowExtractor.extractRaw(const FieldRule(path: 'b'), row), 'true');
      expect(RowExtractor.extractRaw(const FieldRule(path: 'm'), row), isNull);
      expect(RowExtractor.extractRaw(const FieldRule(path: 'items.name', join: '|'), row), 'a|b');
      expect(RowExtractor.extractRaw(const FieldRule(), row), isNull);
    });

    test('Regex 行：分组、block 与越界分组', () {
      final spec = _regexSpec(r'(\w+)=(\d+)');
      final rows = RowExtractor.extract(spec, 'a=1 b=2', sourceId: 'demo');
      final row = rows.first as RegexRow;
      expect(RowExtractor.extractRaw(const FieldRule(), row), 'a=1');
      expect(RowExtractor.extractRaw(const FieldRule(group: 1), row), 'a');
      expect(RowExtractor.extractRaw(const FieldRule(group: 2), row), '1');
      expect(RowExtractor.extractRaw(const FieldRule(group: 0), row), 'a=1');
      expect(RowExtractor.extractRaw(const FieldRule(group: 5), row), isNull);
    });

    test('Dom 行：selector、候选、attr 与无 selector', () {
      final spec = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://api.demo.test/search',
          'dom': {'items': 'li.item'},
          'fields': {'id': 'id', 'title': 'name'},
        },
      }).search;
      final rows = RowExtractor.extract(
        spec,
        '<ul><li class="item"><span class="t">A</span><img src="img.jpg"></li></ul>',
        sourceId: 'demo',
      );
      final row = rows.single as DomRow;
      expect(RowExtractor.extractRaw(const FieldRule(), row), 'A');
      expect(RowExtractor.extractRaw(const FieldRule(selector: '.t'), row), 'A');
      expect(RowExtractor.extractRaw(const FieldRule(selector: 'em|.t'), row), 'A');
      expect(RowExtractor.extractRaw(const FieldRule(selector: 'img', attr: 'SRC'), row), 'img.jpg');
      expect(RowExtractor.extractRaw(const FieldRule(selector: 'img', attr: 'data-missing'), row), isNull);
      expect(RowExtractor.extractRaw(const FieldRule(selector: 'em'), row), isNull);
    });
  });

  group('RowExtractor.applyFilter', () {
    test('startsWith/contains/notContains/equals 组合', () {
      const filter = FilterSpec(path: 'type', startsWith: 's', contains: 'on', notContains: 'zzz', equals: 'song');
      final kept = RowExtractor.applyFilter(_filterRows(), filter, isJson: true);
      expect(kept, hasLength(3));

      const notContains = FilterSpec(path: 'tag', notContains: 'free');
      expect(RowExtractor.applyFilter(_filterRows(), notContains, isJson: true), hasLength(2));

      const equals = FilterSpec(path: 'type', equals: 'album');
      expect(RowExtractor.applyFilter(_filterRows(), equals, isJson: true), hasLength(1));

      expect(RowExtractor.applyFilter(_filterRows(), null, isJson: true), hasLength(5));
    });

    test('非 JSON 忽略 filter', () {
      final rows = RowExtractor.extract(
        _regexSpec(r'\d+'),
        'a1b2',
        sourceId: 'demo',
      );
      const filter = FilterSpec(path: 'type', equals: 'nope');
      expect(RowExtractor.applyFilter(rows, filter, isJson: false), hasLength(2));
    });

    test('过滤日志与空结果 warning', () {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      const filter = FilterSpec(path: 'type', equals: 'song');
      final kept = RowExtractor.applyFilter(
        _filterRows(),
        filter,
        isJson: true,
        logger: logger,
      );
      expect(kept, hasLength(3));
      expect(
        sink.entries.any(
          (entry) =>
              entry.level == LogLevel.info &&
              entry.tag == 'source' &&
              entry.message.contains('过滤 type -> 3/5 条'),
        ),
        isTrue,
      );

      sink.clear();
      final none = RowExtractor.applyFilter(
        _filterRows(),
        const FilterSpec(path: 'type', equals: 'none'),
        isJson: true,
        logger: logger,
      );
      expect(none, isEmpty);
      expect(
        sink.entries.any(
          (entry) =>
              entry.level == LogLevel.info &&
              entry.message.contains('过滤 type -> 0/5 条'),
        ),
        isTrue,
      );
      expect(
        sink.entries.any(
          (entry) =>
              entry.level == LogLevel.warning &&
              entry.message.contains('过滤 type 后没有剩余条目（共 5 条）'),
        ),
        isTrue,
      );
    });
  });

  group('RowExtractor.extractFromResponse 委托', () {
    test('委托给 FieldProcessor 的响应提取', () {
      expect(
        RowExtractor.extractFromResponse(
          body: '<div id="x">Hi</div>',
          rule: const FieldRule(selector: '#x'),
          variables: const {},
        ),
        'Hi',
      );
      expect(
        RowExtractor.extractFromResponse(
          body: '{"a":1}',
          rule: const FieldRule(path: 'a'),
          variables: const {},
        ),
        '1',
      );
    });
  });
}
