import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';
import 'package:yanting/domain/entities/quality.dart';

import 'test_support.dart';

Matcher _throwsIssue(IssueKind kind, [String? messageContains]) {
  final matcher = isA<SourceIssue>().having((issue) => issue.kind, 'kind', kind);
  if (messageContains == null) {
    return throwsA(matcher);
  }
  return throwsA(matcher.having((issue) => issue.message, 'message', contains(messageContains)));
}

Map<String, Object?> _config({
  Map<String, Object?>? search,
  Map<String, Object?>? extra,
  String id = 'demo',
}) {
  return <String, Object?>{
    'id': id,
    'search': search ??
        <String, Object?>{
          'url': 'https://api.demo.test/search',
          'listPath': 'data.list',
          'fields': <String, Object?>{'id': 'id', 'title': 'name'},
        },
    ...?extra,
  };
}

void main() {
  group('SourceConfigParser 顶层与默认值', () {
    test('最小配置的默认值', () {
      final config = parseConfig(_config());

      expect(config.schema, 1);
      expect(config.id, 'demo');
      expect(config.displayName, 'demo');
      expect(config.group, '聚合');
      expect(config.note, '');
      expect(config.probeUrl, isNull);
      expect(config.musicdlClient, isNull);
      expect(config.login, isFalse);
      expect(config.kinds, ['AUDIO']);
      expect(config.qualities, Quality.defaultDeclared);
      expect(config.vars, isEmpty);
      expect(config.stream, isNull);
      expect(config.lyric, isNull);
      expect(config.boot, isNull);
      expect(config.cookieVars, isEmpty);
      expect(config.decode, isNull);
      expect(config.enrich, isNull);

      final search = config.search;
      expect(search.method, 'GET');
      expect(search.headers, isEmpty);
      expect(search.params, isEmpty);
      expect(search.body, isEmpty);
      expect(search.contentType, isNull);
      expect(search.raw, isFalse);
      expect(search.limit, isNull);
      expect(search.coverBase, isNull);
      expect(search.listPath, 'data.list');
      expect(search.regex, isNull);
      expect(search.dom, isNull);
      expect(search.sign, isNull);
      expect(search.extraFields, isEmpty);
      expect(search.emptyOn, isEmpty);
      expect(search.retryOn, isEmpty);
      expect(search.retryTimes, 0);
      expect(search.retryDelayMs, 1000);
      expect(search.filter, isNull);
      expect(search.fallbacks, isEmpty);
      expect(search.retryFirstWord, isFalse);
      expect(search.via, isNull);

      final idRule = search.fields['id']!;
      expect(idRule.path, 'id');
      expect(idRule.required, isTrue);
      final titleRule = search.fields['title']!;
      expect(titleRule.path, 'name');
      expect(titleRule.required, isTrue);
      expect(titleRule.prefix, '');
      expect(titleRule.suffix, '');
      expect(titleRule.trim, isTrue);
      expect(titleRule.stripTags, isFalse);
      expect(titleRule.unit, 'sec');
      expect(titleRule.replace, isEmpty);
      expect(titleRule.group, isNull);
      expect(titleRule.decode, isNull);
      expect(titleRule.thenPattern, isNull);
      expect(titleRule.thenPath, isNull);
    });

    test('显式顶层字段与 vars 解析', () {
      final config = parseConfig(
        _config(
          extra: {
            'schema': 1,
            'displayName': '示例源',
            'group': '平台',
            'note': '说明',
            'probeUrl': 'https://api.demo.test/probe',
            'musicdlClient': 'demo',
            'login': true,
            'kinds': ['VIDEO', 'AUDIOBOOK'],
            'qualities': ['lossless', 'STANDARD'],
            'vars': {'app': 'yanting', 'num': 12, 'flag': true},
            'decode': 'none',
          },
          search: {
            'url': 'https://api.demo.test/search',
            'method': 'POST',
            'headers': {'Referer': 'https://m.demo.test/'},
            'params': {'a': '1'},
            'body': {'b': '2'},
            'contentType': 'application/json',
            'raw': true,
            'limit': '20',
            'coverBase': 'https://img.demo.test/',
            'listPath': 'data.list',
            'fields': {
              'id': 'id',
              'title': 'name',
              'artist': {'path': 'singer', 'required': false},
            },
            'extraFields': {
              'hash': 'hash',
              'sq': {'path': 'sq', 'default': ''},
            },
            'emptyOn': [404, '500'],
            'retryOn': [429, '502'],
            'retryTimes': 2,
            'retryDelayMs': 1500,
            'retryFirstWord': true,
          },
        ),
      );

      expect(config.schema, 1);
      expect(config.displayName, '示例源');
      expect(config.group, '平台');
      expect(config.note, '说明');
      expect(config.probeUrl, 'https://api.demo.test/probe');
      expect(config.musicdlClient, 'demo');
      expect(config.login, isTrue);
      expect(config.kinds, ['VIDEO', 'AUDIOBOOK']);
      expect(config.qualities, [Quality.lossless, Quality.standard]);
      expect(config.vars, {'app': 'yanting', 'num': '12', 'flag': 'true'});
      expect(config.decode, 'none');

      final search = config.search;
      expect(search.method, 'POST');
      expect(search.headers, {'Referer': 'https://m.demo.test/'});
      expect(search.params, {'a': '1'});
      expect(search.body, {'b': '2'});
      expect(search.contentType, 'application/json');
      expect(search.raw, isTrue);
      expect(search.limit, '20');
      expect(search.coverBase, 'https://img.demo.test/');
      expect(search.extraFields.keys, ['hash', 'sq']);
      expect(search.extraFields['hash']!.path, 'hash');
      expect(search.extraFields['hash']!.required, isFalse);
      expect(search.extraFields['sq']!.defaultValue, '');
      expect(search.emptyOn, {404, 500});
      expect(search.retryOn, {429, 502});
      expect(search.retryTimes, 2);
      expect(search.retryDelayMs, 1500);
      expect(search.retryFirstWord, isTrue);
      expect(search.fields['artist']!.required, isFalse);
    });

    test('displayName 为空串时回落到 id', () {
      final config = parseConfig(_config(extra: {'displayName': ''}));
      expect(config.displayName, 'demo');
    });

    test('retryTimes 负值归 0', () {
      final config = parseConfig(
        _config(
          search: {
            'url': 'https://api.demo.test/search',
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
            'retryTimes': -5,
          },
        ),
      );
      expect(config.search.retryTimes, 0);
    });

    test('id 缺失或非法报 parse', () {
      expect(
        () => parseConfig({'search': {'url': 'https://x.test', 'listPath': 'list', 'fields': {'id': 'id', 'title': 'name'}}}),
        _throwsIssue(IssueKind.parse, '配置缺少 id'),
      );
      expect(
        () => parseConfig(_config(id: 'bad id')),
        _throwsIssue(IssueKind.parse, '源 id 只允许'),
      );
      expect(
        () => parseConfig(_config(id: '中文')),
        _throwsIssue(IssueKind.parse, '源 id 只允许'),
      );
    });

    test('schema 只支持整数 1', () {
      expect(
        () => parseConfig(_config(extra: {'schema': 2})),
        _throwsIssue(IssueKind.parse, '只支持 schema 1'),
      );
      expect(
        () => parseConfig(_config(extra: {'schema': '1'})),
        _throwsIssue(IssueKind.parse, '只支持 schema 1'),
      );
      expect(
        () => parseConfig(_config(extra: {'schema': true})),
        _throwsIssue(IssueKind.parse, '只支持 schema 1'),
      );
    });

    test('kinds 过滤非法并回落到 AUDIO', () {
      final filtered = parseConfig(_config(extra: {'kinds': ['VIDEO', 'bogus']}));
      expect(filtered.kinds, ['VIDEO']);

      final fallback = parseConfig(_config(extra: {'kinds': ['bogus']}));
      expect(fallback.kinds, ['AUDIO']);

      final empty = parseConfig(_config(extra: {'kinds': <String>[]}));
      expect(empty.kinds, ['AUDIO']);

      expect(
        () => parseConfig(_config(extra: {'kinds': 'AUDIO'})),
        _throwsIssue(IssueKind.parse, 'kinds 必须是数组'),
      );
    });

    test('qualities 过滤非法并回落到默认档位', () {
      final filtered = parseConfig(
        _config(extra: {'qualities': ['lossless', 'bogus', 'STANDARD']}),
      );
      expect(filtered.qualities, [Quality.lossless, Quality.standard]);

      final fallback = parseConfig(_config(extra: {'qualities': ['bogus']}));
      expect(fallback.qualities, Quality.defaultDeclared);

      final empty = parseConfig(_config(extra: {'qualities': <String>[]}));
      expect(empty.qualities, Quality.defaultDeclared);

      expect(
        () => parseConfig(_config(extra: {'qualities': {'a': 'b'}})),
        _throwsIssue(IssueKind.parse, 'qualities 必须是数组'),
      );
    });

    test('vars 非对象或值非法报 parse', () {
      expect(
        () => parseConfig(_config(extra: {'vars': 'x'})),
        _throwsIssue(IssueKind.parse, 'vars 必须是对象'),
      );
      expect(
        () => parseConfig(_config(extra: {'vars': {'a': {'b': 'c'}}})),
        _throwsIssue(IssueKind.parse, 'vars.a 必须是字符串'),
      );
    });
  });

  group('SourceConfigParser search 校验与形态', () {
    test('缺 search 或非对象报 parse', () {
      expect(
        () => parseConfig({'id': 'demo'}),
        _throwsIssue(IssueKind.parse, '缺 search 段'),
      );
      expect(
        () => parseConfig({'id': 'demo', 'search': 'bad'}),
        _throwsIssue(IssueKind.parse, 'search 必须是对象'),
      );
    });

    test('缺 url、缺三选一、缺 fields 报 parse', () {
      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {'listPath': 'list', 'fields': {'id': 'id', 'title': 'name'}},
        }),
        _throwsIssue(IssueKind.parse, 'search 缺少 url'),
      );
      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {'url': 'https://x.test/s', 'fields': {'id': 'id', 'title': 'name'}},
        }),
        _throwsIssue(IssueKind.parse, '必须给 listPath / regex / dom 之一'),
      );
      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {'url': 'https://x.test/s', 'listPath': 'list'},
        }),
        _throwsIssue(IssueKind.parse, 'search 缺少 fields'),
      );
    });

    test('regex 形态校验与默认 dotall/multiline', () {
      final config = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://x.test/s',
          'regex': {'items': r'<li>(.*?)</li>'},
          'fields': {'id': 'id', 'title': 'name'},
        },
      });
      final regex = config.search.regex!;
      expect(regex.items, r'<li>(.*?)</li>');
      expect(regex.dotall, isTrue);
      expect(regex.multiline, isTrue);
      expect(config.search.dom, isNull);

      final explicit = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://x.test/s',
          'regex': {'items': r'\d+', 'dotall': false, 'multiline': false},
          'fields': {'id': 'id', 'title': 'name'},
        },
      });
      expect(explicit.search.regex!.dotall, isFalse);
      expect(explicit.search.regex!.multiline, isFalse);

      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'regex': {'dotall': true},
            'fields': {'id': 'id', 'title': 'name'},
          },
        }),
        _throwsIssue(IssueKind.parse, 'search.regex 缺少 items'),
      );
      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'regex': {'items': '['},
            'fields': {'id': 'id', 'title': 'name'},
          },
        }),
        _throwsIssue(IssueKind.parse, 'regex.items 写错了'),
      );
    });

    test('dom 形态与 regex 优先于 dom/listPath', () {
      final domConfig = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://x.test/s',
          'dom': {'items': 'li.item'},
          'fields': {'id': 'id', 'title': 'name'},
        },
      });
      expect(domConfig.search.dom!.items, 'li.item');
      expect(domConfig.search.regex, isNull);

      final precedence = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://x.test/s',
          'listPath': 'list',
          'regex': {'items': r'\d+'},
          'dom': {'items': 'li'},
          'fields': {'id': 'id', 'title': 'name'},
        },
      });
      expect(precedence.search.regex, isNotNull);
      expect(precedence.search.dom, isNull);

      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'dom': {'items': ''},
            'fields': {'id': 'id', 'title': 'name'},
          },
        }),
        _throwsIssue(IssueKind.parse, 'search.dom 缺少 items'),
      );
    });

    test('JSON 形态允许 listPath 空串', () {
      final config = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://x.test/s',
          'listPath': '',
          'fields': {'id': 'id', 'title': 'name'},
        },
      });
      expect(config.search.listPath, '');
      expect(config.search.regex, isNull);
      expect(config.search.dom, isNull);
    });

    test('字段对象全部 18 个键解析', () {
      final config = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://x.test/s',
          'listPath': 'list',
          'fields': {
            'id': {
              'path': 'id',
              'pattern': r'id=(\d+)',
              'required': false,
            },
            'title': {
              'regex': r'name=([^&]+)',
              'required': false,
              'group': 2,
              'selector': 'a|b',
              'attr': 'data-src',
              'join': ',',
              'stripTags': true,
              'before': ' - ',
              'replace': [
                ['&amp;', '&'],
                ['a', 'b'],
              ],
              'trim': false,
              'unit': 'ms',
              'fixed': r'${keyword}-${now}',
              'default': '未知',
              'decode': 'base64',
              'thenPattern': r'x(\d+)',
              'thenPath': 'a.b',
              'prefix': 'p-',
              'suffix': '-s',
            },
          },
        },
      });

      final idRule = config.search.fields['id']!;
      expect(idRule.path, 'id');
      expect(idRule.pattern, r'id=(\d+)');
      expect(idRule.required, isTrue);

      final titleRule = config.search.fields['title']!;
      expect(titleRule.path, isNull);
      expect(titleRule.group, 2);
      expect(titleRule.selector, 'a|b');
      expect(titleRule.attr, 'data-src');
      expect(titleRule.pattern, r'name=([^&]+)');
      expect(titleRule.join, ',');
      expect(titleRule.prefix, 'p-');
      expect(titleRule.suffix, '-s');
      expect(titleRule.trim, isFalse);
      expect(titleRule.stripTags, isTrue);
      expect(titleRule.before, ' - ');
      expect(titleRule.replace, [('&amp;', '&'), ('a', 'b')]);
      expect(titleRule.required, isTrue);
      expect(titleRule.unit, 'ms');
      expect(titleRule.fixed, r'${keyword}-${now}');
      expect(titleRule.defaultValue, '未知');
      expect(titleRule.decode, 'base64');
      expect(titleRule.thenPattern, r'x(\d+)');
      expect(titleRule.thenPath, 'a.b');

      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'listPath': 'list',
            'fields': {'id': 5, 'title': 'name'},
          },
        }),
        _throwsIssue(IssueKind.parse, 'search.fields.id 必须是字符串或对象'),
      );
      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'listPath': 'list',
            'fields': {
              'id': 'id',
              'title': 'name',
              'bad': {
                'replace': [
                  ['only-one'],
                ],
              },
            },
          },
        }),
        _throwsIssue(IssueKind.parse, '每项必须是 [from, to]'),
      );
    });

    test('filter、fallbacks 与非法类型校验', () {
      final config = parseConfig({
        'id': 'demo',
        'search': {
          'url': 'https://x.test/s',
          'listPath': 'list',
          'fields': {'id': 'id', 'title': 'name'},
          'filter': {
            'path': 'type',
            'startsWith': 's',
            'contains': 'o',
            'notContains': 'x',
            'equals': 'song',
          },
          'fallbacks': [
            {
              'params': {'a': r'${keyword}'},
              'body': {'b': '1'},
              'min': 3,
            },
            <String, Object?>{},
          ],
        },
      });

      final filter = config.search.filter!;
      expect(filter.path, 'type');
      expect(filter.startsWith, 's');
      expect(filter.contains, 'o');
      expect(filter.notContains, 'x');
      expect(filter.equals, 'song');

      expect(config.search.fallbacks, hasLength(2));
      expect(config.search.fallbacks[0].params, {'a': r'${keyword}'});
      expect(config.search.fallbacks[0].body, {'b': '1'});
      expect(config.search.fallbacks[0].min, 3);
      expect(config.search.fallbacks[1].params, isEmpty);
      expect(config.search.fallbacks[1].body, isEmpty);
      expect(config.search.fallbacks[1].min, isNull);

      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
            'filter': {'contains': 'x'},
          },
        }),
        _throwsIssue(IssueKind.parse, 'search.filter 缺少 path'),
      );
      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
            'fallbacks': 'bad',
          },
        }),
        _throwsIssue(IssueKind.parse, 'search.fallbacks 必须是数组'),
      );
      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
            'fallbacks': ['bad'],
          },
        }),
        _throwsIssue(IssueKind.parse, 'search.fallbacks 每项必须是对象'),
      );
      expect(
        () => parseConfig({
          'id': 'demo',
          'search': {
            'url': 'https://x.test/s',
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
            'emptyOn': 404,
          },
        }),
        _throwsIssue(IssueKind.parse, 'search.emptyOn 必须是数组'),
      );
    });
  });

  group('SourceConfigParser stream 段', () {
    Map<String, Object?> streamConfig(Map<String, Object?> stream) {
      return _config(
        search: {
          'url': 'https://api.demo.test/search',
          'listPath': 'list',
          'fields': {'id': 'id', 'title': 'name'},
        },
        extra: {'stream': stream},
      );
    }

    test('stream 全键解析', () {
      final config = parseConfig(
        streamConfig({
          'url': 'https://api.demo.test/play',
          'method': 'POST',
          'headers': {'Referer': 'https://m.demo.test/'},
          'playHeaders': {'Referer': 'https://p.demo.test/'},
          'playHeadersOff': {
            '127.0.0.1': ['Referer', 'User-Agent'],
            'cdn': 'Referer',
          },
          'params': {'id': r'${songId}'},
          'body': {'k': 'v'},
          'contentType': 'application/json',
          'direct': r'https://d.demo.test/${songId}.mp3',
          'quality': 'lossless',
          'format': 'flac',
          'raw': true,
          'urlPath': 'data.url',
          'match': r'url=(http[^"]+)',
          'join': '',
          'replace': [
            ['http://', 'https://'],
          ],
          'formatFromUrl': true,
          'qualityFromUrl': true,
          'formatFrom': 'data.type',
          'sizeFrom': 'data.size',
          'qualityBy': [
            {'path': 'data.q', 'quality': 'HIRES', 'min': 30},
            {'path': 'data.tag', 'quality': 'lossless', 'equals': 'vip'},
            {'path': 'data.name', 'quality': 'high', 'contains': '标准'},
          ],
          'tiers': [
            {
              'params': {'level': r'${songId}:high'},
              'quality': 'high',
              'format': 'mp3',
              'urlPath': 'data.url',
              'sizeFrom': 'data.size',
              'formatFrom': 'data.fmt',
            },
            {'quality': 'lossless'},
          ],
          'tryAllTiers': true,
          'prepare': {
            'url': 'https://api.demo.test/pre',
            'method': 'POST',
            'headers': {'X': '1'},
            'params': {'p': '1'},
            'body': {'id': r'${songId}'},
            'bodyJson': {'a': 1},
            'contentType': 'application/json',
            'raw': true,
            'take': {
              'playId': {'pattern': r'"playId":"(\d+)"', 'group': 1},
            },
            'poll': {
              'path': 'data.status',
              'until': 'ok',
              'times': 3,
              'delayMs': 100,
            },
            'alt': ['https://alt1.demo.test'],
            'altBodies': ['{"x":1}'],
            'urlPath': 'data.url',
          },
          'follow': true,
          'followNotHost': 'm.demo.test',
          'probe': true,
          'sign': {'kind': 'wbi'},
          'live': {
            'url': r'https://live.demo.test/${songIdBare}',
            'prefix': 'live:',
            'quality': 'STANDARD',
            'format': 'mp3',
            'headers': {'X-Live': '1'},
          },
        }),
      );

      final stream = config.stream!;
      expect(stream.url, 'https://api.demo.test/play');
      expect(stream.method, 'POST');
      expect(stream.headers, {'Referer': 'https://m.demo.test/'});
      expect(stream.playHeaders, {'Referer': 'https://p.demo.test/'});
      expect(stream.playHeadersOff, {
        '127.0.0.1': ['Referer', 'User-Agent'],
        'cdn': ['Referer'],
      });
      expect(stream.params, {'id': r'${songId}'});
      expect(stream.body, {'k': 'v'});
      expect(stream.contentType, 'application/json');
      expect(stream.direct, r'https://d.demo.test/${songId}.mp3');
      expect(stream.quality, 'lossless');
      expect(stream.format, 'flac');
      expect(stream.raw, isTrue);
      expect(stream.urlPath, 'data.url');
      expect(stream.matchPatterns, [r'url=(http[^"]+)']);
      expect(stream.join, '');
      expect(stream.replace, [('http://', 'https://')]);
      expect(stream.formatFromUrl, isTrue);
      expect(stream.qualityFromUrl, isTrue);
      expect(stream.formatFrom, 'data.type');
      expect(stream.sizeFrom, 'data.size');
      expect(stream.qualityBy, hasLength(3));
      expect(stream.qualityBy[0].path, 'data.q');
      expect(stream.qualityBy[0].quality, Quality.hires);
      expect(stream.qualityBy[0].min, 30);
      expect(stream.qualityBy[0].equals, isNull);
      expect(stream.qualityBy[1].equals, 'vip');
      expect(stream.qualityBy[2].contains, '标准');
      expect(stream.tiers, hasLength(2));
      expect(stream.tiers[0].params, {'level': r'${songId}:high'});
      expect(stream.tiers[0].quality, 'high');
      expect(stream.tiers[0].format, 'mp3');
      expect(stream.tiers[0].urlPath, 'data.url');
      expect(stream.tiers[0].sizeFrom, 'data.size');
      expect(stream.tiers[0].formatFrom, 'data.fmt');
      expect(stream.tiers[1].quality, 'lossless');
      expect(stream.tryAllTiers, isTrue);
      expect(stream.follow, isTrue);
      expect(stream.followNotHost, 'm.demo.test');
      expect(stream.probe, isTrue);
      expect(stream.sign!.kind, 'wbi');
      expect(stream.sign!.param, 'sign');
      expect(stream.sign!.algo, 'md5');
      expect(stream.sign!.selfTest, isNull);
      expect(stream.sign!.add, isEmpty);

      final prepare = stream.prepare!;
      expect(prepare.url, 'https://api.demo.test/pre');
      expect(prepare.method, 'POST');
      expect(prepare.headers, {'X': '1'});
      expect(prepare.params, {'p': '1'});
      expect(prepare.body, {'id': r'${songId}'});
      expect(prepare.bodyJson, '{"a":1}');
      expect(prepare.contentType, 'application/json');
      expect(prepare.raw, isTrue);
      expect(prepare.take.keys, ['playId']);
      expect(prepare.take['playId']!.pattern, r'"playId":"(\d+)"');
      expect(prepare.take['playId']!.group, 1);
      expect(prepare.poll!.path, 'data.status');
      expect(prepare.poll!.until, 'ok');
      expect(prepare.poll!.times, 3);
      expect(prepare.poll!.delayMs, 100);
      expect(prepare.alt, ['https://alt1.demo.test']);
      expect(prepare.altBodies, ['{"x":1}']);
      expect(prepare.urlPath, 'data.url');

      final live = stream.live!;
      expect(live.url, r'https://live.demo.test/${songIdBare}');
      expect(live.prefix, 'live:');
      expect(live.quality, 'STANDARD');
      expect(live.format, 'mp3');
      expect(live.headers, {'X-Live': '1'});
    });

    test('match 数组与 join', () {
      final config = parseConfig(
        streamConfig({
          'url': 'https://api.demo.test/play',
          'match': [r'a(.)', r'b(.)'],
          'join': '&',
        }),
      );
      expect(config.stream!.matchPatterns, [r'a(.)', r'b(.)']);
      expect(config.stream!.join, '&');
    });

    test('stream.flow 抛 unsupported', () {
      expect(
        () => parseConfig(streamConfig({'flow': {'x': 1}})),
        _throwsIssue(IssueKind.unsupported, 'stream.flow 暂未实现'),
      );
    });

    test('stream 非法字段报 parse', () {
      expect(
        () => parseConfig(streamConfig({'url': 'https://x.test', 'match': 3})),
        _throwsIssue(IssueKind.parse, 'stream.match 必须是字符串或数组'),
      );
      expect(
        () => parseConfig(streamConfig({'url': 'https://x.test', 'qualityBy': 'bad'})),
        _throwsIssue(IssueKind.parse, 'stream.qualityBy 必须是数组'),
      );
      expect(
        () => parseConfig(streamConfig({
          'url': 'https://x.test',
          'qualityBy': [
            {'path': 'data.q', 'quality': 'bogus'},
          ],
        })),
        _throwsIssue(IssueKind.parse, 'stream.qualityBy 需要 path 和合法 quality'),
      );
      expect(
        () => parseConfig(streamConfig({
          'url': 'https://x.test',
          'qualityBy': [
            {'quality': 'high'},
          ],
        })),
        _throwsIssue(IssueKind.parse, 'stream.qualityBy 需要 path 和合法 quality'),
      );
      expect(
        () => parseConfig(streamConfig({'url': 'https://x.test', 'tiers': 'bad'})),
        _throwsIssue(IssueKind.parse, 'stream.tiers 必须是数组'),
      );
      expect(
        () => parseConfig(streamConfig({'url': 'https://x.test', 'tiers': ['bad']})),
        _throwsIssue(IssueKind.parse, 'stream.tiers 每项必须是对象'),
      );
      expect(
        () => parseConfig(streamConfig({'url': 'https://x.test', 'live': {'prefix': 'live:'}})),
        _throwsIssue(IssueKind.parse, 'stream.live 缺少 url'),
      );
      expect(
        () => parseConfig(streamConfig({'url': 'https://x.test', 'playHeaders': 'bad'})),
        _throwsIssue(IssueKind.parse, 'playHeaders 必须是对象'),
      );
    });
  });

  group('SourceConfigParser sign 段', () {
    Map<String, Object?> signConfig(Map<String, Object?> sign, {String url = 'https://api.demo.test/v1/search'}) {
      return _config(
        search: {
          'url': url,
          'listPath': 'list',
          'fields': {'id': 'id', 'title': 'name'},
          'sign': sign,
        },
      );
    }

    test('md5 文档自检向量通过并解析全部字段', () {
      final config = parseConfig(
        signConfig({
          'param': 'sign',
          'algo': 'md5',
          'salt': '0b50b02fd0d73a9c4c8c3a781c30845f',
          'selfTest': {
            'params': {
              'word': '青花瓷',
              'type': '1',
              'pageNo': '1',
              'pageSize': '12',
              'appid': '16073360',
              'timestamp': '1700000000',
            },
            'path': '/v1/search',
            'expect': '996aede81097db9ed0d2542f571e608d',
          },
        }),
      );

      final sign = config.search.sign!;
      expect(sign.kind, isNull);
      expect(sign.param, 'sign');
      expect(sign.algo, 'md5');
      expect(sign.input, r'${paramsSorted}');
      expect(sign.salt, '0b50b02fd0d73a9c4c8c3a781c30845f');
      expect(sign.saltFirst, isFalse);
      expect(sign.strip, isNull);
      expect(sign.charSort, isFalse);
      expect(sign.upper, isFalse);
      expect(sign.add, isEmpty);
      expect(sign.selfTest!.path, '/v1/search');
      expect(sign.selfTest!.params['word'], '青花瓷');
      expect(sign.selfTest!.expect, '996aede81097db9ed0d2542f571e608d');
    });

    test('sha1 标志位自检向量通过', () {
      final config = parseConfig(
        signConfig(
          {
            'input': r'${params}${path}',
            'algo': 'sha1',
            'salt': 'kuwotest',
            'saltFirst': true,
            'strip': 'alnum',
            'charSort': true,
            'upper': false,
            'add': {'x': '1'},
            'selfTest': {
              'params': {'a': 'x-y', 'b': '2'},
              'path': '/api/play/music/v2/checkRight',
              'expect': 'de576d3b9e0510fa2634b3041a2ff49756bcbca3',
            },
          },
          url: 'https://api.demo.test/api/play/music/v2/checkRight',
        ),
      );
      final sign = config.search.sign!;
      expect(sign.input, r'${params}${path}');
      expect(sign.algo, 'sha1');
      expect(sign.saltFirst, isTrue);
      expect(sign.strip, 'alnum');
      expect(sign.charSort, isTrue);
      expect(sign.upper, isFalse);
      expect(sign.add, {'x': '1'});
      expect(sign.selfTest!.path, '/api/play/music/v2/checkRight');
    });

    test('selfTest 缺失/不匹配/缺字段报 parse', () {
      expect(
        () => parseConfig(signConfig({'algo': 'md5', 'salt': 's'})),
        _throwsIssue(IssueKind.parse, '缺少 selfTest'),
      );
      expect(
        () => parseConfig(signConfig({
          'algo': 'md5',
          'selfTest': {
            'params': {'a': '1'},
            'expect': '0000',
          },
        })),
        _throwsIssue(IssueKind.parse, '自检不通过'),
      );
      expect(
        () => parseConfig(signConfig({
          'algo': 'md5',
          'selfTest': {
            'params': {'a': '1'},
          },
        })),
        _throwsIssue(IssueKind.parse, '缺少 params 或 expect'),
      );
      expect(
        () => parseConfig(signConfig({
          'algo': 'md5',
          'selfTest': {'expect': '0000'},
        })),
        _throwsIssue(IssueKind.parse, '缺少 params 或 expect'),
      );
    });

    test('wbi 免 selfTest，kind 只认 wbi，algo 白名单', () {
      final config = parseConfig(signConfig({'kind': 'wbi', 'param': 'x', 'salt': 's'}));
      expect(config.search.sign!.kind, 'wbi');
      expect(config.search.sign!.selfTest, isNull);

      expect(
        () => parseConfig(signConfig({'kind': 'other'})),
        _throwsIssue(IssueKind.parse, 'sign.kind 只认 [wbi]'),
      );
      expect(
        () => parseConfig(signConfig({
          'algo': 'sha512',
          'selfTest': {
            'params': {'a': '1'},
            'expect': '0',
          },
        })),
        _throwsIssue(IssueKind.parse, 'sign.algo 不支持'),
      );
    });
  });

  group('SourceConfigParser lyric 段', () {
    Map<String, Object?> lyricConfig(Map<String, Object?> lyric) {
      return _config(
        search: {
          'url': 'https://api.demo.test/search',
          'listPath': 'list',
          'fields': {'id': 'id', 'title': 'name'},
        },
        extra: {'lyric': lyric},
      );
    }

    test('search 与 download 默认值', () {
      final searchOnly = parseConfig(
        lyricConfig({
          'search': {
            'url': 'https://api.demo.test/lyric/search',
            'listPath': 'data',
            'idPath': 'id',
            'keyPath': 'key',
          },
        }),
      );
      final search = searchOnly.lyric!.search!;
      expect(search.method, 'GET');
      expect(search.headers, isEmpty);
      expect(search.params, isEmpty);
      expect(search.body, isEmpty);
      expect(search.contentType, isNull);
      expect(search.listPath, 'data');
      expect(search.idPath, 'id');
      expect(search.keyPath, 'key');
      expect(searchOnly.lyric!.download, isNull);

      final downloadOnly = parseConfig(
        lyricConfig({
          'download': {'url': r'https://api.demo.test/lyric/${id}'},
        }),
      );
      final download = downloadOnly.lyric!.download!;
      expect(download.method, 'GET');
      expect(download.contentPath, 'content');
      expect(download.base64, isFalse);
      expect(download.mustContain, '[0');
      expect(download.selector, isNull);
      expect(downloadOnly.lyric!.search, isNull);
    });

    test('search+download 显式字段', () {
      final config = parseConfig(
        lyricConfig({
          'search': {
            'url': 'https://api.demo.test/lyric/search',
            'method': 'POST',
            'headers': {'X': '1'},
            'params': {'a': '1'},
            'body': {'b': '2'},
            'contentType': 'application/json',
            'listPath': 'data',
            'idPath': 'id',
            'keyPath': 'key',
          },
          'download': {
            'url': r'https://api.demo.test/lyric/${id}',
            'method': 'POST',
            'headers': {'Y': '2'},
            'params': {'c': '3'},
            'body': {'d': '4'},
            'contentType': 'application/x-www-form-urlencoded',
            'contentPath': '',
            'base64': true,
            'mustContain': '[00',
            'selector': '#lrc|.lyric',
          },
        }),
      );
      final lyric = config.lyric!;
      expect(lyric.search!.method, 'POST');
      expect(lyric.search!.contentType, 'application/json');
      final download = lyric.download!;
      expect(download.method, 'POST');
      expect(download.headers, {'Y': '2'});
      expect(download.params, {'c': '3'});
      expect(download.body, {'d': '4'});
      expect(download.contentType, 'application/x-www-form-urlencoded');
      expect(download.contentPath, '');
      expect(download.base64, isTrue);
      expect(download.mustContain, '[00');
      expect(download.selector, '#lrc|.lyric');
    });

    test('lyric 缺少必需字段报 parse', () {
      expect(
        () => parseConfig(lyricConfig(<String, Object?>{})),
        _throwsIssue(IssueKind.parse, 'lyric 至少需要 search 或 download'),
      );
      expect(
        () => parseConfig(lyricConfig({'search': {'idPath': 'id', 'keyPath': 'key'}})),
        _throwsIssue(IssueKind.parse, 'lyric.search 缺少 url'),
      );
      expect(
        () => parseConfig(lyricConfig({'search': {'url': 'https://x.test', 'keyPath': 'key'}})),
        _throwsIssue(IssueKind.parse, 'lyric.search 缺少 idPath 或 keyPath'),
      );
      expect(
        () => parseConfig(lyricConfig({'search': {'url': 'https://x.test', 'idPath': 'id'}})),
        _throwsIssue(IssueKind.parse, 'lyric.search 缺少 idPath 或 keyPath'),
      );
      expect(
        () => parseConfig(lyricConfig({'download': {'contentPath': 'content'}})),
        _throwsIssue(IssueKind.parse, 'lyric.download 缺少 url'),
      );
    });
  });

  group('SourceConfigParser boot/cookieVars/enrich/via', () {
    test('boot 扁平结构解析', () {
      final config = parseConfig(
        _config(
          extra: {
            'boot': {
              'url': 'https://api.demo.test/boot',
              'method': 'POST',
              'params': {'a': '1'},
              'bodyJson': '{"x":1}',
              'take': {
                'token': {'pattern': r'token=([^;]+)', 'group': 1},
                'ck': 'ck',
              },
              'cookie': 'ck',
              'header': {'X-Token': 'token'},
            },
          },
        ),
      );
      final boot = config.boot!;
      expect(boot.step.url, 'https://api.demo.test/boot');
      expect(boot.step.method, 'POST');
      expect(boot.step.params, {'a': '1'});
      expect(boot.step.bodyJson, '{"x":1}');
      expect(boot.step.take.keys, ['token', 'ck']);
      expect(boot.step.take['token']!.pattern, r'token=([^;]+)');
      expect(boot.step.take['token']!.group, 1);
      expect(boot.step.take['ck']!.path, 'ck');
      expect(boot.cookieVar, 'ck');
      expect(boot.header, {'X-Token': 'token'});
    });

    test('boot 嵌套 step 解析与错误校验', () {
      final config = parseConfig(
        _config(
          extra: {
            'boot': {
              'cookie': 'ck',
              'header': {'X-T': 'token'},
              'step': {
                'url': 'https://api.demo.test/nboot',
                'headers': {'X-Req': '1'},
                'take': {'token': 't'},
              },
            },
          },
        ),
      );
      final boot = config.boot!;
      expect(boot.step.url, 'https://api.demo.test/nboot');
      expect(boot.step.headers, {'X-Req': '1'});
      expect(boot.step.take['token']!.path, 't');
      expect(boot.cookieVar, 'ck');
      expect(boot.header, {'X-T': 'token'});

      expect(
        () => parseConfig(_config(extra: {'boot': {'method': 'GET'}})),
        _throwsIssue(IssueKind.parse, 'boot 缺少 url'),
      );
      expect(
        () => parseConfig(_config(extra: {
          'boot': {
            'step': {'method': 'GET'},
          },
        })),
        _throwsIssue(IssueKind.parse, 'boot.step 缺少 url'),
      );
      expect(
        () => parseConfig(_config(extra: {
          'boot': {
            'url': 'https://x.test',
            'poll': {'path': 'data.status'},
          },
        })),
        _throwsIssue(IssueKind.parse, 'poll 缺少 path 或 until'),
      );
      expect(
        () => parseConfig(_config(extra: {
          'boot': {
            'url': 'https://x.test',
            'bodyJson': 5,
          },
        })),
        _throwsIssue(IssueKind.parse, 'bodyJson 必须是字符串或对象'),
      );
      expect(
        () => parseConfig(_config(extra: {
          'boot': {
            'url': 'https://x.test',
            'header': 'bad',
          },
        })),
        _throwsIssue(IssueKind.parse, 'boot.header 必须是对象'),
      );
    });

    test('cookieVars 解析与校验', () {
      final config = parseConfig(
        _config(
          extra: {
            'cookieVars': {
              'csrf': {
                'domain': 'demo.test',
                'pattern': r'csrf=([^;]+)',
                'group': 1,
                'trimStart': 'x',
                'default': 'fallback',
              },
              'plain': {'domain': 'demo.test'},
            },
          },
        ),
      );
      final csrf = config.cookieVars['csrf']!;
      expect(csrf.domain, 'demo.test');
      expect(csrf.pattern, r'csrf=([^;]+)');
      expect(csrf.group, 1);
      expect(csrf.trimStart, 'x');
      expect(csrf.defaultValue, 'fallback');
      final plain = config.cookieVars['plain']!;
      expect(plain.domain, 'demo.test');
      expect(plain.pattern, isNull);
      expect(plain.group, 1);
      expect(plain.trimStart, isNull);
      expect(plain.defaultValue, isNull);

      expect(
        () => parseConfig(_config(extra: {
          'cookieVars': {
            'csrf': {'pattern': 'x'},
          },
        })),
        _throwsIssue(IssueKind.parse, 'cookieVars.csrf 缺少 domain'),
      );
      expect(
        () => parseConfig(_config(extra: {
          'cookieVars': {'csrf': 'bad'},
        })),
        _throwsIssue(IssueKind.parse, 'cookieVars.csrf 必须是对象'),
      );
    });

    test('enrich 解析与校验', () {
      final config = parseConfig(
        _config(
          extra: {
            'enrich': {
              'url': r'https://api.demo.test/enrich/${songId}',
              'durationPath': 'data.duration',
              'unit': 'ms',
            },
          },
        ),
      );
      final enrich = config.enrich!;
      expect(enrich.url, r'https://api.demo.test/enrich/${songId}');
      expect(enrich.durationPath, 'data.duration');
      expect(enrich.unit, 'ms');

      final defaultUnit = parseConfig(
        _config(
          extra: {
            'enrich': {
              'url': 'https://api.demo.test/enrich',
              'durationPath': 'data.duration',
            },
          },
        ),
      );
      expect(defaultUnit.enrich!.unit, 's');

      expect(
        () => parseConfig(_config(extra: {
          'enrich': {'durationPath': 'data.duration'},
        })),
        _throwsIssue(IssueKind.parse, 'enrich 缺少 url'),
      );
      expect(
        () => parseConfig(_config(extra: {
          'enrich': {'url': 'https://api.demo.test/enrich'},
        })),
        _throwsIssue(IssueKind.parse, 'enrich 缺少 durationPath'),
      );
    });

    test('search.via 解析、等待时间钳制与校验', () {
      Map<String, Object?> viaConfig(Map<String, Object?> via) {
        return _config(
          search: {
            'via': via,
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
          },
        );
      }

      final clampedLow = parseConfig(
        viaConfig({
          'web': r'https://web.demo.test/search?q=${keyword:q}',
          'match': r'https://cdn\.demo\.test/[^"]+\.mp3',
          'wait': 500,
          'cookieHost': 'web.demo.test',
          'mobileUa': false,
          'click': '#play',
        }),
      );
      expect(clampedLow.search.url, isNull);
      final via = clampedLow.search.via!;
      expect(via.web, r'https://web.demo.test/search?q=${keyword:q}');
      expect(via.match, r'https://cdn\.demo\.test/[^"]+\.mp3');
      expect(via.waitMs, 2000);
      expect(via.cookieHost, 'web.demo.test');
      expect(via.mobileUa, isFalse);
      expect(via.click, '#play');

      final defaults = parseConfig(
        viaConfig({
          'web': 'https://web.demo.test',
          'match': 'm',
        }),
      );
      expect(defaults.search.via!.waitMs, 20000);
      expect(defaults.search.via!.mobileUa, isTrue);
      expect(defaults.search.via!.cookieHost, isNull);
      expect(defaults.search.via!.click, isNull);

      final clampedHigh = parseConfig(
        viaConfig({
          'web': 'https://web.demo.test',
          'match': 'm',
          'wait': 999999,
        }),
      );
      expect(clampedHigh.search.via!.waitMs, 120000);

      final withUrl = parseConfig(
        _config(
          search: {
            'url': 'https://api.demo.test/search',
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
            'via': {'web': 'https://web.demo.test', 'match': 'm'},
          },
        ),
      );
      expect(withUrl.search.url, 'https://api.demo.test/search');
      expect(withUrl.search.via, isNotNull);

      expect(
        () => parseConfig(viaConfig({'match': 'm'})),
        _throwsIssue(IssueKind.parse, 'search.via 缺少 web'),
      );
      expect(
        () => parseConfig(viaConfig({'web': 'https://web.demo.test'})),
        _throwsIssue(IssueKind.parse, 'search.via 缺少 match'),
      );
    });
  });
}
