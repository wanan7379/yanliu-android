import 'dart:convert';

import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';
import 'package:yanting/core/logging/redacting_logger.dart';
import 'package:yanting/core/network/cookie_jar.dart';
import 'package:yanting/core/network/request_gateway.dart';
import 'package:yanting/data/sources/engine/signer.dart';

import 'test_support.dart';

class _FakeWbiKeyProvider implements WbiKeyProvider {
  _FakeWbiKeyProvider(this.keys);

  final WbiKeys keys;
  int calls = 0;

  @override
  Future<WbiKeys> keysFor({
    required RequestGateway gateway,
    required String sourceId,
  }) async {
    calls++;
    return keys;
  }
}

String _listBody(List<String> ids) {
  return jsonEncode({
    'list': [
      for (final id in ids) {'id': id, 'name': 'title-$id'},
    ],
  });
}

String _dataListBody(List<String> ids) {
  return jsonEncode({
    'data': {
      'list': [
        for (final id in ids) {'id': id, 'name': 'title-$id'},
      ],
    },
  });
}

Matcher _issue(IssueKind kind, {int? statusCode, String? message}) {
  var matcher = isA<SourceIssue>().having((issue) => issue.kind, 'kind', kind);
  if (statusCode != null) {
    matcher = matcher.having((issue) => issue.statusCode, 'statusCode', statusCode);
  }
  if (message != null) {
    matcher = matcher.having((issue) => issue.message, 'message', contains(message));
  }
  return throwsA(matcher);
}

bool _hasLog(
  InMemoryLogSink sink,
  LogLevel level,
  String contains,
) {
  return sink.entries.any(
    (entry) =>
        entry.level == level &&
        entry.tag == 'source' &&
        entry.message.contains(contains),
  );
}

Map<String, Object?> _minimalSearch({
  Map<String, Object?>? extra,
}) {
  return {
    'url': 'https://api.demo.test/search',
    'listPath': 'list',
    'fields': {'id': 'id', 'title': 'name'},
    ...?extra,
  };
}

void main() {
  group('JSON 搜索', () {
    test('模板、请求头、字段管道、coverBase、extraFields 与 limit 模板', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final clock = FakeClock();
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({
            'data': {
              'list': [
                {
                  'id': 's1',
                  'name': '晴天',
                  'artist': '周杰伦',
                  'album': '叶惠美',
                  'pic': 'cover/1.jpg',
                  'duration': 269,
                  'paid': '1',
                  'extra': 'e1',
                  'hash': 'h1',
                  'sq': 'sq1',
                },
                {
                  'id': 's2',
                  'name': '七里香',
                  'artist': '周杰伦',
                  'album': '',
                  'pic': 'https://cdn.test/p.jpg',
                  'duration': '215.5',
                  'paid': '0',
                  'extra': 'e2',
                  'hash': 'h2',
                },
                {
                  'id': 's3',
                  'name': '稻香',
                  'artist': '周杰伦',
                  'album': null,
                  'pic': '',
                  'duration': 0,
                  'paid': 'true',
                  'extra': 'e3',
                  'sq': 'sq3',
                },
              ],
            },
          }),
        );
      });
      final source = buildSource(
        {
          'id': 'demo',
          'vars': {'app': 'yanting'},
          'search': {
            'url': r'https://api.demo.test/v1/search/${keyword:path}',
            'headers': {'X-App': r'${app}', 'X-Page': r'${page1}'},
            'params': {
              'q': r'${keyword}',
              'p': r'${page}',
              'n': r'${size}',
              'ts': r'${nowSec}',
            },
            'coverBase': 'https://img.demo.test/',
            'listPath': 'data.list',
            'fields': {
              'id': 'id',
              'title': {'path': 'name', 'prefix': '《', 'suffix': '》'},
              'artist': 'artist',
              'album': {'path': 'album', 'default': '未知专辑'},
              'cover': 'pic',
              'duration': {'path': 'duration', 'unit': 'sec'},
              'paid': 'paid',
              'extra': 'extra',
            },
            'extraFields': {
              'hash': 'hash',
              'sq': {'path': 'sq', 'default': ''},
            },
          },
        },
        transport: transport,
        clock: clock,
        logger: logger,
      );

      final songs = await source.search('周 杰伦', page: 1, size: 10);
      expect(songs, hasLength(3));
      expect(songs[0].id, 's1');
      expect(songs[0].sourceId, 'demo');
      expect(songs[0].title, '《晴天》');
      expect(songs[0].artist, '周杰伦');
      expect(songs[0].album, '叶惠美');
      expect(songs[0].cover, 'https://img.demo.test/cover/1.jpg');
      expect(songs[0].durationMs, 269000);
      expect(songs[0].paid, isTrue);
      expect(songs[0].extra, '{"hash":"h1","sq":"sq1"}');

      expect(songs[1].id, 's2');
      expect(songs[1].album, '未知专辑');
      expect(songs[1].cover, 'https://cdn.test/p.jpg');
      expect(songs[1].durationMs, 215500);
      expect(songs[1].paid, isFalse);
      expect(songs[1].extra, '{"hash":"h2","sq":""}');

      expect(songs[2].id, 's3');
      expect(songs[2].album, '未知专辑');
      expect(songs[2].cover, '');
      expect(songs[2].durationMs, 0);
      expect(songs[2].paid, isTrue);
      expect(songs[2].extra, '{"hash":"","sq":"sq3"}');

      final request = transport.requests.single;
      expect(request.method, 'GET');
      expect(request.body, isNull);
      expect(request.contentType, isNull);
      expect(request.uri.pathSegments.join('/'), 'v1/search/周 杰伦');
      expect(request.uri.toString(), contains('%E5%91%A8%20%E6%9D%B0%E4%BC%A6'));
      expect(request.uri.queryParameters['q'], '周 杰伦');
      expect(request.uri.queryParameters['p'], '1');
      expect(request.uri.queryParameters['n'], '10');
      expect(
        request.uri.queryParameters['ts'],
        '${clock.now().millisecondsSinceEpoch ~/ 1000}',
      );
      expect(request.headers['X-App'], 'yanting');
      expect(request.headers['X-Page'], '2');
    });

    test('limit 模板按最终变量截断', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: _dataListBody(['1', '2', '3', '4', '5']));
      });
      final config = minimalJsonSearchConfig(
        searchExtra: {'limit': r'${size}'},
      );
      final source = buildSource(config, transport: transport);
      final two = await source.search('x', size: 2);
      expect(two.map((song) => song.id), ['1', '2']);
      final all = await source.search('x', size: 10);
      expect(all, hasLength(5));

      final invalidSource = buildSource(
        minimalJsonSearchConfig(searchExtra: {'limit': 'abc'}),
        transport: transport,
      );
      expect(await invalidSource.search('x'), hasLength(5));

      final negativeSource = buildSource(
        minimalJsonSearchConfig(searchExtra: {'limit': '-1'}),
        transport: transport,
      );
      expect(await negativeSource.search('x'), hasLength(5));
    });
  });

  group('POST 请求体', () {
    test('JSON body 与 contentType', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: _listBody(['1']));
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': {
            'url': 'https://api.demo.test/v1/search',
            'method': 'POST',
            'contentType': 'application/json; charset=utf-8',
            'body': {'k': r'${keyword}', 'page': r'${page}'},
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
          },
        },
        transport: transport,
      );
      final songs = await source.search('周杰伦');
      expect(songs.single.title, 'title-1');
      final request = transport.requests.single;
      expect(request.method, 'POST');
      expect(request.contentType, 'application/json; charset=utf-8');
      expect(request.body, '{"k":"周杰伦","page":"0"}');
      expect(request.uri.query, isEmpty);
    });

    test('默认 form body 与 URL 编码', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: _listBody(['1']));
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': {
            'url': 'https://api.demo.test/v1/search',
            'method': 'POST',
            'body': {'k': r'${keyword}', 'raw': 'a&b=c d'},
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
          },
        },
        transport: transport,
      );
      await source.search('周杰伦');
      final request = transport.requests.single;
      expect(request.method, 'POST');
      expect(request.contentType, 'application/x-www-form-urlencoded');
      expect(
        request.body,
        'k=%E5%91%A8%E6%9D%B0%E4%BC%A6&raw=a%26b%3Dc+d',
      );
    });

    test('GET 无 body 时 body/contentType 为空', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: _jsonListResponse());
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(),
        },
        transport: transport,
      );
      await source.search('a');
      final request = transport.requests.single;
      expect(request.method, 'GET');
      expect(request.body, isNull);
      expect(request.contentType, isNull);
    });
  });

  group('regex 与 dom 搜索', () {
    test('regex 行提取、字段 pattern、fixed 与忽略 filter/extraFields', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: '<ul>'
              '<li data-id="1"><span class="t">晴天</span>歌手：周杰伦</li>'
              '<li data-id="2"><span class="t">七里香</span>歌手：周杰伦</li>'
              '</ul>',
        );
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': {
            'url': r'https://api.demo.test/search?kw=${keyword:q}',
            'regex': {'items': r'<li data-id="(\d+)">(.*?)</li>'},
            'fields': {
              'id': {'group': 1},
              'title': {'pattern': r'<span class="t">([^<]+)</span>'},
              'artist': {'pattern': r'歌手：([^<]+)'},
              'extra': {'fixed': 'rx'},
            },
            'filter': {'path': 'id', 'equals': '999'},
            'extraFields': {'hash': 'hash'},
          },
        },
        transport: transport,
      );
      final songs = await source.search('周杰伦');
      expect(songs, hasLength(2));
      expect(songs[0].id, '1');
      expect(songs[0].title, '晴天');
      expect(songs[0].artist, '周杰伦');
      expect(songs[0].extra, 'rx');
      expect(songs[1].id, '2');
      expect(songs[1].title, '七里香');
      expect(transport.requests.single.uri.queryParameters['kw'], '周杰伦');
    });

    test('dom 行提取、selector/attr 与忽略 filter/extraFields', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: '<ul>'
              '<li class="item"><a data-id="d1" href="/s/1"><span class="title">晴天</span></a>'
              '<span class="singer">周杰伦</span><img src="img/1.jpg"></li>'
              '<li class="item"><a data-id="d2" href="/s/2"><span class="title">七里香</span></a>'
              '<img src="img/2.jpg"></li>'
              '</ul>',
        );
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': {
            'url': 'https://api.demo.test/search',
            'dom': {'items': 'li.item'},
            'fields': {
              'id': {'selector': 'a', 'attr': 'data-id'},
              'title': {'selector': '.title'},
              'artist': {'selector': '.artist|.singer'},
              'cover': {'selector': 'img', 'attr': 'src'},
              'extra': {'fixed': 'dom'},
            },
            'filter': {'path': 'id', 'equals': 'nope'},
            'extraFields': {'hash': 'hash'},
          },
        },
        transport: transport,
      );
      final songs = await source.search('x');
      expect(songs, hasLength(2));
      expect(songs[0].id, 'd1');
      expect(songs[0].title, '晴天');
      expect(songs[0].artist, '周杰伦');
      expect(songs[0].cover, 'img/1.jpg');
      expect(songs[0].extra, 'dom');
      expect(songs[1].id, 'd2');
      expect(songs[1].title, '七里香');
      expect(songs[1].artist, '');
      expect(songs[1].cover, 'img/2.jpg');
      expect(songs[1].extra, 'dom');
    });
  });

  group('emptyOn 与 retryOn', () {
    test('emptyOn 命中返回空列表并记日志', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async => fakeResponse(404));
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(extra: {'emptyOn': [404]}),
        },
        transport: transport,
        logger: logger,
      );
      final songs = await source.search('x');
      expect(songs, isEmpty);
      expect(transport.requests, hasLength(1));
      expect(_hasLog(sink, LogLevel.info, '搜索无结果（HTTP 404）'), isTrue);
    });

    test('未配置 emptyOn 时 404 抛出 notFound', () async {
      final transport = FakeTransport((request) async => fakeResponse(404));
      final source = buildSource(
        {'id': 'demo', 'search': _minimalSearch()},
        transport: transport,
      );
      await expectLater(
        source.search('x'),
        _issue(IssueKind.notFound, statusCode: 404),
      );
    });

    test('retryOn 按状态码退避重试并成功', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final clock = FakeClock();
      var attempts = 0;
      final transport = FakeTransport((request) async {
        attempts++;
        if (attempts <= 2) {
          return fakeResponse(500, body: 'oops');
        }
        return fakeResponse(200, body: _listBody(['1']));
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'retryOn': [500],
              'retryTimes': 2,
              'retryDelayMs': 1500,
            },
          ),
        },
        transport: transport,
        clock: clock,
        logger: logger,
      );
      final songs = await source.search('x');
      expect(songs.single.id, '1');
      expect(transport.requests, hasLength(3));
      expect(
        clock.sleeps.where((d) => d == const Duration(milliseconds: 1500)).length,
        2,
      );
      expect(_hasLog(sink, LogLevel.info, 'HTTP 500，第 1/2 次退避重试'), isTrue);
      expect(_hasLog(sink, LogLevel.info, 'HTTP 500，第 2/2 次退避重试'), isTrue);
    });

    test('retryOn 重试耗尽抛出最后一次错误', () async {
      final clock = FakeClock();
      final transport = FakeTransport(
        (request) async => fakeResponse(500, body: 'oops'),
      );
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'retryOn': [500],
              'retryTimes': 2,
              'retryDelayMs': 1500,
            },
          ),
        },
        transport: transport,
        clock: clock,
      );
      await expectLater(
        source.search('x'),
        _issue(IssueKind.network, statusCode: 500),
      );
      expect(transport.requests, hasLength(3));
      expect(
        clock.sleeps.where((d) => d == const Duration(milliseconds: 1500)).length,
        2,
      );
    });

    test('不在 retryOn 的状态码不重试', () async {
      final transport = FakeTransport(
        (request) async => fakeResponse(500, body: 'oops'),
      );
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'retryOn': [502],
              'retryTimes': 2,
              'retryDelayMs': 1500,
            },
          ),
        },
        transport: transport,
      );
      await expectLater(
        source.search('x'),
        _issue(IssueKind.network, statusCode: 500),
      );
      expect(transport.requests, hasLength(1));
    });
  });

  group('fallbacks 与 retryFirstWord', () {
    test('fallbacks 覆盖 params、按 min 判断并按 id 去重保序', () async {
      final transport = FakeTransport((request) async {
        final src = request.uri.queryParameters['src'];
        switch (src) {
          case 'main':
            return fakeResponse(200, body: _listBody(['id1']));
          case 'fb1':
            return fakeResponse(200, body: _listBody(['id1', 'id2']));
          case 'fb2':
            return fakeResponse(200, body: _listBody(['id2', 'id3']));
          default:
            return fakeResponse(200, body: _listBody(['id4']));
        }
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'params': {'q': r'${keyword}', 'src': 'main'},
              'fallbacks': [
                {
                  'params': {'src': 'fb1', 'extra': r'${size}'},
                  'min': 2,
                },
                {
                  'params': {'src': 'fb2'},
                },
                {
                  'params': {'src': 'fb3'},
                  'min': 2,
                },
              ],
            },
          ),
        },
        transport: transport,
      );
      final songs = await source.search('周', size: 20);
      expect(songs.map((song) => song.id), ['id1', 'id2', 'id3']);
      expect(transport.requests, hasLength(3));
      expect(transport.requests[0].uri.queryParameters['src'], 'main');
      expect(transport.requests[1].uri.queryParameters['src'], 'fb1');
      expect(transport.requests[1].uri.queryParameters['extra'], '20');
      expect(transport.requests[1].uri.queryParameters['q'], '周');
      expect(transport.requests[2].uri.queryParameters['src'], 'fb2');
      expect(
        transport.requests[2].uri.queryParameters.containsKey('extra'),
        isFalse,
      );
    });

    test('fallback body 覆盖', () async {
      final transport = FakeTransport((request) async {
        if (request.body == '{"k":"main"}') {
          return fakeResponse(200, body: _listBody(const []));
        }
        return fakeResponse(200, body: _listBody(['id9']));
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': {
            'url': 'https://api.demo.test/search',
            'method': 'POST',
            'contentType': 'application/json',
            'body': {'k': 'main'},
            'fallbacks': [
              {
                'body': {'k': 'alt'},
              },
            ],
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
          },
        },
        transport: transport,
      );
      final songs = await source.search('x');
      expect(songs.single.id, 'id9');
      expect(transport.requests.map((r) => r.body), ['{"k":"main"}', '{"k":"alt"}']);
    });

    test('retryFirstWord 空格词为空时按首词重做整轮', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        final q = request.uri.queryParameters['q'] ?? '';
        if (q.contains(' ')) {
          return fakeResponse(200, body: _listBody(const []));
        }
        return fakeResponse(200, body: _listBody(['id1']));
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'params': {'q': r'${keyword}'},
              'retryFirstWord': true,
            },
          ),
        },
        transport: transport,
        logger: logger,
      );
      final songs = await source.search('周杰伦 晴天');
      expect(songs.single.id, 'id1');
      expect(transport.requests, hasLength(2));
      expect(
        transport.requests.map((r) => r.uri.queryParameters['q']),
        ['周杰伦 晴天', '周杰伦'],
      );
      expect(_hasLog(sink, LogLevel.info, '按首词重试：周杰伦'), isTrue);
    });

    test('retryFirstWord 无空格或已有结果时不重试', () async {
      final emptyTransport = FakeTransport(
        (request) async => fakeResponse(200, body: _listBody(const [])),
      );
      final emptySource = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'params': {'q': r'${keyword}'},
              'retryFirstWord': true,
            },
          ),
        },
        transport: emptyTransport,
      );
      expect(await emptySource.search('晴天'), isEmpty);
      expect(emptyTransport.requests, hasLength(1));

      final hitTransport = FakeTransport(
        (request) async => fakeResponse(200, body: _listBody(['id1'])),
      );
      final hitSource = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'params': {'q': r'${keyword}'},
              'retryFirstWord': true,
            },
          ),
        },
        transport: hitTransport,
      );
      expect(await hitSource.search('周杰伦 晴天'), hasLength(1));
      expect(hitTransport.requests, hasLength(1));
    });
  });

  group('decode 与 via', () {
    test('decode migu 报 unsupported，未知 decode 报 parse，none 正常', () async {
      final transport = FakeTransport(
        (request) async => fakeResponse(200, body: _listBody(['1'])),
      );
      final miguSource = buildSource(
        {
          'id': 'demo',
          'decode': 'migu',
          'search': _minimalSearch(),
        },
        transport: transport,
      );
      await expectLater(
        miguSource.search('x'),
        _issue(IssueKind.unsupported, message: 'decode: migu'),
      );

      final unknownSource = buildSource(
        {
          'id': 'demo',
          'decode': 'weird',
          'search': _minimalSearch(),
        },
        transport: transport,
      );
      await expectLater(
        unknownSource.search('x'),
        _issue(IssueKind.parse, message: '不认识的 decode：weird'),
      );

      final noneSource = buildSource(
        {
          'id': 'demo',
          'decode': 'none',
          'search': _minimalSearch(),
        },
        transport: transport,
      );
      expect(await noneSource.search('x'), hasLength(1));
    });

    test('search.via 报 unsupported 且不发请求', () async {
      final transport = FakeTransport((request) async {
        throw StateError('不应发请求');
      });
      final source = buildSource(
        {
          'id': 'demo',
          'search': {
            'via': {
              'web': r'https://web.demo.test/search?q=${keyword:q}',
              'match': r'https://cdn\.demo\.test/[^"]+\.mp3',
            },
            'listPath': 'list',
            'fields': {'id': 'id', 'title': 'name'},
          },
        },
        transport: transport,
      );
      await expectLater(
        source.search('x'),
        _issue(IssueKind.unsupported, message: 'search.via'),
      );
      expect(transport.requests, isEmpty);
    });
  });

  group('签名与 cookieVars 集成', () {
    test('search sign md5：add 参与摘要并随每次调用更新时间', () async {
      final clock = FakeClock();
      final transport = FakeTransport(
        (request) async => fakeResponse(200, body: _listBody(['1'])),
      );
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'params': {'a': '1', 'b': '2'},
              'sign': {
                'param': 'sign',
                'algo': 'md5',
                'salt': 's',
                'input': r'${paramsSorted}',
                'add': {'ts': r'${nowSec}'},
                'selfTest': {
                  'params': {'x': '1', 'y': '2'},
                  'path': '/',
                  'expect': '114bed790b2459ea49411e692e4f3241',
                },
              },
            },
          ),
        },
        transport: transport,
        clock: clock,
      );

      await source.search('x');
      final nowSec = clock.now().millisecondsSinceEpoch ~/ 1000;
      final expected = md5
          .convert(utf8.encode('a=1&b=2&ts=$nowSec' 's'))
          .toString();
      final firstQuery = transport.requests.single.uri.queryParameters;
      expect(firstQuery, {
        'a': '1',
        'b': '2',
        'ts': '$nowSec',
        'sign': expected,
      });

      clock.advance(const Duration(seconds: 1));
      await source.search('x');
      final nextSec = nowSec + 1;
      final expectedNext = md5
          .convert(utf8.encode('a=1&b=2&ts=$nextSec' 's'))
          .toString();
      final secondQuery = transport.requests[1].uri.queryParameters;
      expect(secondQuery['ts'], '$nextSec');
      expect(secondQuery['sign'], expectedNext);
    });

    test('search sign wbi：rawQuery 直接拼接到 URL', () async {
      final clock = FakeClock(DateTime.utc(2023, 11, 14, 22, 13, 20));
      final provider = _FakeWbiKeyProvider(
        const WbiKeys(
          imgKey: '7cd084941338484aae1ad9425b84077c',
          subKey: '4932caff0ff746eab6f01bf08b70ac45',
        ),
      );
      final transport = FakeTransport(
        (request) async => fakeResponse(200, body: _listBody(['1'])),
      );
      final source = buildSource(
        {
          'id': 'demo',
          'search': _minimalSearch(
            extra: {
              'params': {'bvid': 'BV1xx', 'foo': "bar!'()* baz"},
              'sign': {'kind': 'wbi'},
            },
          ),
        },
        transport: transport,
        clock: clock,
        wbiKeyProvider: provider,
      );
      final songs = await source.search('x');
      expect(songs.single.id, '1');
      expect(provider.calls, 1);
      final request = transport.requests.single;
      expect(
        request.uri.query,
        'bvid=BV1xx&foo=bar%20baz&wts=1700000000&w_rid=408bdcff3f65652ad45ca88d557a3626',
      );
      expect(request.uri.queryParameters['bvid'], 'BV1xx');
      expect(request.uri.queryParameters['foo'], 'bar baz');
    });

    test('cookieVars 在登录态变化后即时生效', () async {
      final jar = SourceCookieJar();
      jar.putCookies('demo', const [
        StoredCookie(name: 'csrf', value: 'abc', domain: 'api.demo.test'),
      ]);
      final transport = FakeTransport(
        (request) async => fakeResponse(200, body: _listBody(['1'])),
      );
      final source = buildSource(
        {
          'id': 'demo',
          'cookieVars': {
            'csrf': {
              'domain': 'api.demo.test',
              'pattern': 'csrf=([^;]+)',
              'default': 'none',
            },
          },
          'search': _minimalSearch(
            extra: {
              'params': {'csrf': r'${csrf}'},
            },
          ),
        },
        transport: transport,
        cookieJar: jar,
      );
      await source.search('x');
      expect(transport.requests[0].uri.queryParameters['csrf'], 'abc');
      jar.clear('demo');
      await source.search('x');
      expect(transport.requests[1].uri.queryParameters['csrf'], 'none');
    });
  });

  group('boot 引导', () {
    test('扁平 boot 提取 cookie/header 只执行一次且同名配置头优先', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        if (request.uri.path == '/boot') {
          return fakeResponse(200, body: 'token=T123\nck=SESSION=xyz');
        }
        return fakeResponse(200, body: _listBody(['1']));
      });
      final source = buildSource(
        {
          'id': 'demo',
          'boot': {
            'url': 'https://api.demo.test/boot',
            'take': {
              'token': {'pattern': r'token=([^\s;]+)'},
              'ck': {'pattern': r'ck=([^\s;]+)'},
            },
            'cookie': 'ck',
            'header': {'X-Token': 'token', 'X-Boot': 'token'},
          },
          'search': _minimalSearch(
            extra: {
              'headers': {'X-Boot': 'mine'},
              'params': {'k': r'${keyword}'},
            },
          ),
        },
        transport: transport,
        logger: logger,
      );

      expect(await source.search('a'), hasLength(1));
      expect(await source.search('b'), hasLength(1));
      expect(transport.requests, hasLength(3));
      expect(transport.requests[0].uri.path, '/boot');
      expect(transport.requests[0].headers.containsKey('X-Token'), isFalse);
      final searchRequest = transport.requests[1];
      expect(searchRequest.uri.path, '/search');
      expect(searchRequest.uri.queryParameters['k'], 'a');
      expect(searchRequest.headers['X-Token'], 'T123');
      expect(searchRequest.headers['X-Boot'], 'mine');
      expect(searchRequest.headers['Cookie'], 'SESSION=xyz');
      expect(transport.requests[2].headers['X-Token'], 'T123');
      expect(_hasLog(sink, LogLevel.info, 'boot 完成'), isTrue);
    });

    test('boot 失败不缓存并记录 warning，下次重试成功', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      var bootCalls = 0;
      final transport = FakeTransport((request) async {
        if (request.uri.path == '/boot') {
          bootCalls++;
          return fakeResponse(
            200,
            body: bootCalls == 1 ? 'nope' : 'token=GOOD',
          );
        }
        return fakeResponse(200, body: _listBody(['1']));
      });
      final source = buildSource(
        {
          'id': 'demo',
          'boot': {
            'url': 'https://api.demo.test/boot',
            'take': {
              'token': {'pattern': r'token=([^\s;]+)'},
            },
            'header': {'X-Token': 'token'},
          },
          'search': _minimalSearch(),
        },
        transport: transport,
        logger: logger,
      );

      expect(await source.search('a'), hasLength(1));
      expect(transport.requests, hasLength(2));
      expect(transport.requests[0].uri.path, '/boot');
      expect(transport.requests[1].uri.path, '/search');
      expect(transport.requests[1].headers.containsKey('X-Token'), isFalse);
      expect(_hasLog(sink, LogLevel.warning, 'boot 引导失败'), isTrue);

      expect(await source.search('b'), hasLength(1));
      expect(transport.requests, hasLength(4));
      expect(transport.requests[2].uri.path, '/boot');
      expect(transport.requests[3].headers['X-Token'], 'GOOD');
      expect(bootCalls, 2);
      expect(_hasLog(sink, LogLevel.info, 'boot 完成'), isTrue);
    });

    test('嵌套 boot.step 请求与头/cookie 注入', () async {
      final transport = FakeTransport((request) async {
        if (request.uri.path == '/nboot') {
          return fakeResponse(200, body: '{"token":"T9","ck":"sid=99"}');
        }
        return fakeResponse(200, body: _listBody(['1']));
      });
      final source = buildSource(
        {
          'id': 'demo',
          'boot': {
            'cookie': 'ck',
            'header': {'X-Took': 'token'},
            'step': {
              'url': 'https://api.demo.test/nboot',
              'method': 'POST',
              'body': {'a': '1'},
              'contentType': 'application/json',
              'headers': {'X-Req': 'bootreq'},
              'take': {
                'token': {'pattern': r'"token":"([^"]+)"'},
                'ck': {'pattern': r'"ck":"([^"]+)"'},
              },
            },
          },
          'search': _minimalSearch(),
        },
        transport: transport,
      );

      expect(await source.search('x'), hasLength(1));
      final bootRequest = transport.requests[0];
      expect(bootRequest.uri.path, '/nboot');
      expect(bootRequest.method, 'POST');
      expect(bootRequest.headers['X-Req'], 'bootreq');
      expect(bootRequest.contentType, 'application/json');
      expect(bootRequest.body, '{"a":"1"}');
      final searchRequest = transport.requests[1];
      expect(searchRequest.headers['X-Took'], 'T9');
      expect(searchRequest.headers['Cookie'], 'sid=99');
    });

    test('boot.poll 暂未实现时 warning 并继续搜索', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport(
        (request) async => fakeResponse(200, body: _listBody(['1'])),
      );
      final source = buildSource(
        {
          'id': 'demo',
          'boot': {
            'url': 'https://api.demo.test/boot',
            'poll': {'path': 'data.status', 'until': 'ok'},
          },
          'search': _minimalSearch(),
        },
        transport: transport,
        logger: logger,
      );

      expect(await source.search('x'), hasLength(1));
      expect(transport.requests, hasLength(1));
      expect(transport.requests.single.uri.path, '/search');
      expect(_hasLog(sink, LogLevel.warning, 'boot.poll 暂未实现'), isTrue);
    });
  });
}

String _jsonListResponse() => _listBody(['1']);
