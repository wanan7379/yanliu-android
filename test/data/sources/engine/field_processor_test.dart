import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/data/sources/engine/field_processor.dart';
import 'package:yanting/data/sources/engine/source_config.dart';

void main() {
  group('FieldProcessor 管道', () {
    test('pattern -> stripTags -> 实体 -> before -> replace -> trim -> prefix/suffix', () {
      const rule = FieldRule(
        pattern: r'<div>(.*?)</div>',
        stripTags: true,
        before: ' | ',
        replace: [
          ('A', 'Z'),
          ('Z', 'Y'),
        ],
        prefix: '[',
        suffix: ']',
      );
      final result = FieldProcessor.process(
        'pre<div><i>  A &amp; B | cut </i></div>post',
        rule,
        variables: const {},
      );
      expect(result, '[Y & B]');
    });

    test('HTML 实体先解码再应用 before', () {
      const rule = FieldRule(before: '& ');
      expect(
        FieldProcessor.process('A &amp; B', rule, variables: const {}),
        'A',
      );
    });

    test('before 未命中时保持原样', () {
      const rule = FieldRule(before: 'x');
      expect(
        FieldProcessor.process('abc', rule, variables: const {}),
        'abc',
      );
    });

    test('trim 默认开启，可关闭', () {
      expect(
        FieldProcessor.process('  a  ', const FieldRule(), variables: const {}),
        'a',
      );
      expect(
        FieldProcessor.process(
          '  a  ',
          const FieldRule(trim: false),
          variables: const {},
        ),
        '  a  ',
      );
    });

    test('fixed 模板填充并优先于原始值', () {
      const rule = FieldRule(fixed: r'${keyword}-${now}');
      expect(
        FieldProcessor.process(
          'ignored',
          rule,
          variables: const {'keyword': '歌', 'now': '123'},
        ),
        '歌-123',
      );
      expect(
        FieldProcessor.process(
          null,
          const FieldRule(fixed: r' ${keyword} '),
          variables: const {'keyword': '歌'},
        ),
        '歌',
      );
    });

    test('缺失时 default 优先于 required，非 required 返回空串', () {
      const plain = FieldRule(path: 'x');
      expect(FieldProcessor.process(null, plain, variables: const {}), '');
      expect(FieldProcessor.process('', plain, variables: const {}), '');

      const required = FieldRule(path: 'x', required: true);
      expect(FieldProcessor.process(null, required, variables: const {}), isNull);
      expect(FieldProcessor.process('  ', required, variables: const {}), isNull);

      const withDefault = FieldRule(path: 'x', required: true, defaultValue: '默认');
      expect(
        FieldProcessor.process(null, withDefault, variables: const {}),
        '默认',
      );
      expect(
        FieldProcessor.process('值', withDefault, variables: const {}),
        '值',
      );

      const emptyDefault = FieldRule(path: 'x', required: true, defaultValue: '');
      expect(
        FieldProcessor.process(null, emptyDefault, variables: const {}),
        isNull,
      );
    });

    test('pattern 无匹配或无捕获组返回 null', () {
      const rule = FieldRule(pattern: r'id=(\d+)', required: true);
      expect(FieldProcessor.process('nope', rule, variables: const {}), isNull);
      const noGroup = FieldRule(pattern: r'\d+', required: true);
      expect(FieldProcessor.process('123', noGroup, variables: const {}), isNull);
    });

    test('patternAlreadyApplied 跳过 pattern', () {
      const rule = FieldRule(pattern: r'^x(.*)$', required: true);
      expect(
        FieldProcessor.process(
          'hello',
          rule,
          variables: const {},
          patternAlreadyApplied: true,
        ),
        'hello',
      );
      expect(
        FieldProcessor.process('hello', rule, variables: const {}),
        isNull,
      );
    });

    test('decode base64 后接 thenPattern', () {
      final encoded = base64.encode(utf8.encode('{"name":"abc123"}'));
      const rule = FieldRule(decode: 'base64', thenPattern: r'"name":"([a-z0-9]+)"');
      expect(
        FieldProcessor.process(encoded, rule, variables: const {}),
        'abc123',
      );
      expect(
        FieldProcessor.process('a', rule, variables: const {}),
        '',
      );
      expect(
        FieldProcessor.process(
          encoded,
          const FieldRule(decode: 'base64', thenPattern: r'"other":"(.*?)"', required: true),
          variables: const {},
        ),
        isNull,
      );
      expect(
        FieldProcessor.process(
          encoded,
          const FieldRule(decode: 'base64', thenPattern: r'abc', required: true),
          variables: const {},
        ),
        isNull,
      );
    });
  });

  group('decodeBase64Lenient', () {
    test('空白、URL-safe、缺 padding 与非法输入', () {
      expect(decodeBase64Lenient('aGVs\nbG8='), 'hello');
      expect(decodeBase64Lenient('8J-YgA=='), '😀');
      expect(decodeBase64Lenient('8J+YgA=='), '😀');
      expect(decodeBase64Lenient('aGVsbG8'), 'hello');
      expect(decodeBase64Lenient(''), '');
      expect(decodeBase64Lenient('   '), '');
      expect(decodeBase64Lenient('a'), isNull);
      expect(decodeBase64Lenient('!!!!'), isNull);
    });
  });

  group('decodeHtmlEntities', () {
    test('常见实体与数字实体', () {
      expect(
        decodeHtmlEntities('&quot;A&quot; &#39;B&#39; &lt;c&gt; &amp;nbsp; &nbsp;'),
        '"A" \'B\' <c> &nbsp;  ',
      );
      expect(decodeHtmlEntities('&#x4E2D;&#25991;'), '中文');
      expect(decodeHtmlEntities('plain'), 'plain');
      expect(decodeHtmlEntities('&#xZZ;&#bad;'), '&#xZZ;&#bad;');
    });
  });

  group('parseDurationMs', () {
    test('sec/ms/mmss 以及非法输入', () {
      expect(FieldProcessor.parseDurationMs('12.5', 'sec'), 12500);
      expect(FieldProcessor.parseDurationMs('500', 'ms'), 500);
      expect(FieldProcessor.parseDurationMs('3:45', 'mmss'), 225000);
      expect(FieldProcessor.parseDurationMs('1:02:03', 'mmss'), 3723000);
      expect(FieldProcessor.parseDurationMs('42', 'mmss'), 42000);
      expect(FieldProcessor.parseDurationMs('1:1.5', 'mmss'), 61500);
      expect(FieldProcessor.parseDurationMs(' 7 ', 'sec'), 7000);
      expect(FieldProcessor.parseDurationMs('12', 'bogus'), 12000);
      expect(FieldProcessor.parseDurationMs('abc', 'sec'), 0);
      expect(FieldProcessor.parseDurationMs('abc', 'ms'), 0);
      expect(FieldProcessor.parseDurationMs('1:2:3:4', 'mmss'), 0);
      expect(FieldProcessor.parseDurationMs('1:x', 'mmss'), 0);
      expect(FieldProcessor.parseDurationMs('', 'sec'), 0);
    });
  });

  group('parsePaid', () {
    test('1/true 忽略大小写', () {
      expect(FieldProcessor.parsePaid(null), isFalse);
      expect(FieldProcessor.parsePaid('1'), isTrue);
      expect(FieldProcessor.parsePaid('true'), isTrue);
      expect(FieldProcessor.parsePaid('TRUE'), isTrue);
      expect(FieldProcessor.parsePaid(' true '), isTrue);
      expect(FieldProcessor.parsePaid('0'), isFalse);
      expect(FieldProcessor.parsePaid('false'), isFalse);
      expect(FieldProcessor.parsePaid('yes'), isFalse);
      expect(FieldProcessor.parsePaid(''), isFalse);
    });
  });

  group('applyCoverBase', () {
    test('拼接相对路径、跳过绝对地址与空值', () {
      expect(
        FieldProcessor.applyCoverBase('cover.jpg', 'https://img.test/base/'),
        'https://img.test/base/cover.jpg',
      );
      expect(
        FieldProcessor.applyCoverBase('/cover.jpg', 'https://img.test/base'),
        'https://img.test/base/cover.jpg',
      );
      expect(
        FieldProcessor.applyCoverBase('https://x.test/a.jpg', 'https://img.test'),
        'https://x.test/a.jpg',
      );
      expect(FieldProcessor.applyCoverBase('', 'https://img.test'), '');
      expect(FieldProcessor.applyCoverBase('cover.jpg', null), 'cover.jpg');
      expect(FieldProcessor.applyCoverBase('cover.jpg', ''), 'cover.jpg');
    });
  });

  group('parseSizeBytes', () {
    test('纯字节、1024 进位的单位与非法输入', () {
      expect(FieldProcessor.parseSizeBytes(null), 0);
      expect(FieldProcessor.parseSizeBytes(''), 0);
      expect(FieldProcessor.parseSizeBytes('  '), 0);
      expect(FieldProcessor.parseSizeBytes('12345'), 12345);
      expect(FieldProcessor.parseSizeBytes('12,345'), 12345);
      expect(FieldProcessor.parseSizeBytes('123.9'), 123);
      expect(FieldProcessor.parseSizeBytes('8.01 MB'), 8399093);
      expect(FieldProcessor.parseSizeBytes('512 KB'), 524288);
      expect(FieldProcessor.parseSizeBytes('1.5 GB'), 1610612736);
      expect(FieldProcessor.parseSizeBytes('10B'), 10);
      expect(FieldProcessor.parseSizeBytes('10 b'), 10);
      expect(FieldProcessor.parseSizeBytes('5 m'), 5242880);
      expect(FieldProcessor.parseSizeBytes('2 tb'), 2199023255552);
      expect(FieldProcessor.parseSizeBytes('abc'), 0);
      expect(FieldProcessor.parseSizeBytes('5 xb'), 0);
      expect(FieldProcessor.parseSizeBytes('-5 MB'), 0);
    });
  });

  group('FieldProcessor.extractFromResponse', () {
    test('JSON path 候选与 thenPath', () {
      expect(
        FieldProcessor.extractFromResponse(
          body: '{"a":{"b":"x"},"alt":"y"}',
          rule: const FieldRule(path: 'a.b|alt'),
          variables: const {},
        ),
        'x',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: '{"a":{"b":"x"},"alt":"y"}',
          rule: const FieldRule(path: 'missing|alt'),
          variables: const {},
        ),
        'y',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: '{"a":"","b":"y"}',
          rule: const FieldRule(path: 'a|b'),
          variables: const {},
        ),
        'y',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: '{"raw":"{\\"p\\":{\\"x\\":\\"deep\\"}}"}',
          rule: const FieldRule(path: 'raw', thenPath: 'p.x'),
          variables: const {},
        ),
        'deep',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: '{"raw":{"p":{"x":"deep"}}}',
          rule: const FieldRule(path: 'raw', thenPath: 'p.x'),
          variables: const {},
        ),
        '',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: r'{"raw":"{\\u0022p\\u0022:{\\u0022x\\u0022:\\u0022v\\u0022}}"}',
          rule: const FieldRule(path: 'raw', thenPath: 'p.x'),
          variables: const {},
        ),
        'v',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: 'not json',
          rule: const FieldRule(path: 'a', required: true),
          variables: const {},
        ),
        isNull,
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: '{"a":"x"}',
          rule: const FieldRule(path: 'missing'),
          variables: const {},
        ),
        '',
      );
    });

    test('applyThenPath 处理字面量转义引号', () {
      expect(FieldProcessor.applyThenPath(r'{\u0022a\u0022:1}', 'a'), '1');
      expect(FieldProcessor.applyThenPath('not json', 'a'), isNull);
      expect(FieldProcessor.applyThenPath(null, 'a'), isNull);
    });

    test('pattern 与 group 0/1', () {
      expect(
        FieldProcessor.extractFromResponse(
          body: 'id=123&name=abc',
          rule: const FieldRule(pattern: r'id=(\d+)'),
          variables: const {},
        ),
        '123',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: 'id=123&name=abc',
          rule: const FieldRule(pattern: r'id=\d+', group: 0),
          variables: const {},
        ),
        'id=123',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: 'nothing',
          rule: const FieldRule(pattern: r'id=(\d+)', required: true),
          variables: const {},
        ),
        isNull,
      );
    });

    test('selector、attr、候选与回退', () {
      const body = '<div class="s"><a href="/x" data-id="7">Title</a></div>';
      expect(
        FieldProcessor.extractFromResponse(
          body: body,
          rule: const FieldRule(selector: 'a', attr: 'DATA-ID'),
          variables: const {},
        ),
        '7',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: body,
          rule: const FieldRule(selector: '.s a'),
          variables: const {},
        ),
        'Title',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: body,
          rule: const FieldRule(selector: 'em|a'),
          variables: const {},
        ),
        'Title',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: body,
          rule: const FieldRule(selector: 'em'),
          variables: const {},
        ),
        '',
      );
      expect(
        FieldProcessor.extractFromResponse(
          body: body,
          rule: const FieldRule(selector: 'a', attr: 'data-missing'),
          variables: const {},
        ),
        '',
      );
    });

    test('fixed 直接返回模板值', () {
      expect(
        FieldProcessor.extractFromResponse(
          body: '',
          rule: const FieldRule(fixed: r'${keyword}X'),
          variables: const {'keyword': 'k'},
        ),
        'kX',
      );
    });
  });
}
