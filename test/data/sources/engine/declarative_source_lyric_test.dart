import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/domain/entities/song.dart';

import 'test_support.dart';

Map<String, dynamic> _lyricConfig(Map<String, dynamic> lyric) {
  return <String, dynamic>{
    'id': 'demo',
    'search': <String, dynamic>{
      'url': 'https://api.demo.test/search',
      'listPath': 'list',
      'fields': <String, dynamic>{'id': 'id', 'title': 'name'},
    },
    'lyric': lyric,
  };
}

Map<String, dynamic> _enrichConfig(Map<String, dynamic> enrich) {
  return <String, dynamic>{
    'id': 'demo',
    'search': <String, dynamic>{
      'url': 'https://api.demo.test/search',
      'listPath': 'list',
      'fields': <String, dynamic>{'id': 'id', 'title': 'name'},
    },
    'enrich': enrich,
  };
}

Song _song({
  String id = 's1',
  String title = '晴天',
  String artist = '周杰伦',
  int durationMs = 246000,
  String extra = '{"hash":"H1"}',
}) {
  return Song(
    id: id,
    sourceId: 'demo',
    title: title,
    artist: artist,
    durationMs: durationMs,
    extra: extra,
  );
}

void main() {
  group('歌词两步获取', () {
    test('search 参数、listPath、idPath/keyPath 注入 download 变量', () async {
      final transport = FakeTransport((request) async {
        if (request.uri.path == '/lyric/search') {
          return fakeResponse(
            200,
            body: jsonEncode({
              'data': {
                'list': [
                  {'id': 'L9', 'key': 'K7', 'name': '晴天'},
                ],
              },
            }),
          );
        }
        return fakeResponse(
          200,
          body: jsonEncode({'content': '[00:01.00]晴天\n[00:02.00]雨'}),
        );
      });
      final source = buildSource(
        _lyricConfig({
          'search': {
            'url': 'https://api.demo.test/lyric/search',
            'params': {
              'artist': r'${artist}',
              'title': r'${title}',
              'kw': r'${artist} - ${title}',
              'durationMs': r'${durationMs}',
              'hash': r'${extra.hash}',
            },
            'listPath': 'data.list[0]',
            'idPath': 'id',
            'keyPath': 'key',
          },
          'download': {
            'url': r'https://api.demo.test/lyric/download/${id}/${key}',
            'params': {
              'id': r'${id}',
              'key': r'${key}',
              'songId': r'${songId}',
            },
            'contentPath': 'content',
          },
        }),
        transport: transport,
      );
      final text = await source.lyric(_song());
      expect(text, '[00:01.00]晴天\n[00:02.00]雨');
      expect(transport.requests, hasLength(2));
      final searchReq = transport.requests[0];
      expect(searchReq.uri.path, '/lyric/search');
      expect(searchReq.uri.queryParameters['artist'], '周杰伦');
      expect(searchReq.uri.queryParameters['title'], '晴天');
      expect(searchReq.uri.queryParameters['kw'], '周杰伦 - 晴天');
      expect(searchReq.uri.queryParameters['durationMs'], '246000');
      expect(searchReq.uri.queryParameters['hash'], 'H1');
      final downloadReq = transport.requests[1];
      expect(downloadReq.uri.path, '/lyric/download/L9/K7');
      expect(downloadReq.uri.queryParameters['id'], 'L9');
      expect(downloadReq.uri.queryParameters['key'], 'K7');
      expect(downloadReq.uri.queryParameters['songId'], 's1');
    });

    test('仅 download 且 contentPath 为空串时返回原始 body', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: '[00:01]raw lyric  ');
      });
      final source = buildSource(
        _lyricConfig({
          'download': {
            'url': r'https://api.demo.test/raw/${songId}',
            'contentPath': '',
          },
        }),
        transport: transport,
      );
      final text = await source.lyric(_song(id: 's2'));
      expect(text, '[00:01]raw lyric  ');
      expect(transport.requests.single.uri.path, '/raw/s2');
    });

    test('contentPath 默认 content，缺失字段返回 null', () async {
      var responseBody = jsonEncode({'content': '[00:01]默认路径'});
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: responseBody);
      });
      final source = buildSource(
        _lyricConfig({
          'download': {'url': 'https://api.demo.test/lyric'},
        }),
        transport: transport,
      );
      expect(await source.lyric(_song()), '[00:01]默认路径');
      responseBody = jsonEncode(<String, dynamic>{
        'data': <String, dynamic>{},
      });
      expect(await source.lyric(_song()), isNull);
    });

    test('base64 解码成功与非法 base64 返回 null', () async {
      final encoded = base64.encode(utf8.encode('[00:01.00]解码歌词'));
      var responseBody = jsonEncode({'content': encoded});
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: responseBody);
      });
      final source = buildSource(
        _lyricConfig({
          'download': {
            'url': 'https://api.demo.test/lyric',
            'base64': true,
          },
        }),
        transport: transport,
      );
      expect(await source.lyric(_song()), '[00:01.00]解码歌词');
      responseBody = jsonEncode({'content': 'a'});
      expect(await source.lyric(_song()), isNull);
    });

    test('mustContain 不符返回 null，可自定义通过', () async {
      var responseBody = jsonEncode({'content': '纯文本没有时间轴'});
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: responseBody);
      });
      final defaultSource = buildSource(
        _lyricConfig({
          'download': {'url': 'https://api.demo.test/lyric'},
        }),
        transport: transport,
      );
      expect(await defaultSource.lyric(_song()), isNull);

      final customSource = buildSource(
        _lyricConfig({
          'download': {
            'url': 'https://api.demo.test/lyric',
            'mustContain': '纯文本',
          },
        }),
        transport: transport,
      );
      expect(await customSource.lyric(_song()), '纯文本没有时间轴');
    });

    test('内容响应非 JSON 或路径非标量返回 null', () async {
      var responseBody = 'not json';
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: responseBody);
      });
      final source = buildSource(
        _lyricConfig({
          'download': {'url': 'https://api.demo.test/lyric'},
        }),
        transport: transport,
      );
      expect(await source.lyric(_song()), isNull);
      responseBody = jsonEncode({'content': {'nested': 'x'}});
      expect(await source.lyric(_song()), isNull);
    });

    test('selector 候选、换行、去标签、实体与 trim', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: '<html><body>'
              '<div class="empty"></div>'
              '<pre id="lyrics">  [00:01.00]<span>你 &amp; 我</span>'
              '<br>line2<br/>line3  </pre>'
              '</body></html>',
        );
      });
      final source = buildSource(
        _lyricConfig({
          'download': {
            'url': 'https://api.demo.test/lyric/page',
            'selector': '#missing|#lyrics',
          },
        }),
        transport: transport,
      );
      final text = await source.lyric(_song());
      expect(text, '[00:01.00]你 & 我\nline2\nline3');
    });

    test('selector 未命中返回 null', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: '<p>no lyric</p>');
      });
      final source = buildSource(
        _lyricConfig({
          'download': {
            'url': 'https://api.demo.test/lyric/page',
            'selector': '#lrc',
          },
        }),
        transport: transport,
      );
      expect(await source.lyric(_song()), isNull);
    });

    test('搜索或下载 HTTP 500 时吞异常返回 null', () async {
      final searchFailTransport = FakeTransport((request) async {
        return fakeResponse(500, body: 'boom');
      });
      final searchFailSource = buildSource(
        _lyricConfig({
          'search': {
            'url': 'https://api.demo.test/lyric/search',
            'listPath': 'data.list[0]',
            'idPath': 'id',
            'keyPath': 'key',
          },
          'download': {'url': r'https://api.demo.test/lyric/${id}'},
        }),
        transport: searchFailTransport,
      );
      expect(await searchFailSource.lyric(_song()), isNull);
      expect(searchFailTransport.requests, hasLength(1));

      final downloadFailTransport = FakeTransport((request) async {
        return fakeResponse(500, body: 'boom');
      });
      final downloadFailSource = buildSource(
        _lyricConfig({
          'download': {'url': 'https://api.demo.test/lyric'},
        }),
        transport: downloadFailTransport,
      );
      expect(await downloadFailSource.lyric(_song()), isNull);
      expect(downloadFailTransport.requests, hasLength(1));
    });

    test('search 缺少 id 或 key 时返回 null 且不发起下载', () async {
      var responseBody = jsonEncode({
        'cand': {'id': 'L1'},
      });
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: responseBody);
      });
      final source = buildSource(
        _lyricConfig({
          'search': {
            'url': 'https://api.demo.test/lyric/search',
            'listPath': 'cand',
            'idPath': 'id',
            'keyPath': 'key',
          },
          'download': {'url': r'https://api.demo.test/lyric/${id}/${key}'},
        }),
        transport: transport,
      );
      expect(await source.lyric(_song()), isNull);
      expect(transport.requests, hasLength(1));

      responseBody = jsonEncode({
        'cand': {'id': '', 'key': 'K'},
      });
      expect(await source.lyric(_song()), isNull);
      expect(transport.requests, hasLength(2));

      responseBody = jsonEncode({'data': <Object?>[]});
      expect(await source.lyric(_song()), isNull);
      expect(transport.requests, hasLength(3));

      responseBody = 'not json';
      expect(await source.lyric(_song()), isNull);
      expect(transport.requests, hasLength(4));
    });

    test('无 lyric 配置或无 download 时返回 null 且不发请求', () async {
      final transport = FakeTransport((request) async {
        throw StateError('不应发请求');
      });
      final noLyric = buildSource(minimalJsonSearchConfig(), transport: transport);
      expect(await noLyric.lyric(_song()), isNull);

      final searchOnly = buildSource(
        _lyricConfig({
          'search': {
            'url': 'https://api.demo.test/lyric/search',
            'listPath': 'data.list[0]',
            'idPath': 'id',
            'keyPath': 'key',
          },
        }),
        transport: transport,
      );
      expect(await searchOnly.lyric(_song()), isNull);
      expect(transport.requests, isEmpty);
    });
  });

  group('enrichDuration 补时长', () {
    test('按 extra.ch/pid 拼 URL，秒换算与单位 ms 原值', () async {
      var responseBody = jsonEncode({'data': {'duration': 123}});
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: responseBody);
      });
      final source = buildSource(
        _enrichConfig({
          'url': r'https://api.demo.test/enrich/${songId}?ch=${extra.ch}&pid=${extra.pid}',
          'durationPath': 'data.duration',
        }),
        transport: transport,
      );
      final song = _song(id: 's1', extra: '{"ch":"c1","pid":"p2"}');
      expect(await source.enrichDuration(song), 123000);
      final request = transport.requests.single;
      expect(request.uri.path, '/enrich/s1');
      expect(request.uri.queryParameters['ch'], 'c1');
      expect(request.uri.queryParameters['pid'], 'p2');

      final msSource = buildSource(
        _enrichConfig({
          'url': r'https://api.demo.test/enrich/${songId}',
          'durationPath': 'data.duration',
          'unit': 'ms',
        }),
        transport: transport,
      );
      responseBody = jsonEncode({'data': {'duration': 123456}});
      expect(await msSource.enrichDuration(_song()), 123456);
    });

    test('缺字段、非法、非正数、非 JSON 与 HTTP 失败返回 null', () async {
      var responseBody = jsonEncode(<String, dynamic>{
        'data': <String, dynamic>{},
      });
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: responseBody);
      });
      final source = buildSource(
        _enrichConfig({
          'url': r'https://api.demo.test/enrich/${songId}',
          'durationPath': 'data.duration',
        }),
        transport: transport,
      );
      expect(await source.enrichDuration(_song()), isNull);

      responseBody = jsonEncode({'data': {'duration': 'abc'}});
      expect(await source.enrichDuration(_song()), isNull);

      responseBody = jsonEncode({'data': {'duration': 0}});
      expect(await source.enrichDuration(_song()), isNull);

      responseBody = jsonEncode({'data': {'duration': '-5'}});
      expect(await source.enrichDuration(_song()), isNull);

      responseBody = 'not json';
      expect(await source.enrichDuration(_song()), isNull);

      final before = transport.requests.length;
      final noEnrich = buildSource(minimalJsonSearchConfig(), transport: transport);
      expect(await noEnrich.enrichDuration(_song()), isNull);
      expect(transport.requests.length, before);

      final failTransport = FakeTransport((request) async {
        return fakeResponse(500, body: 'boom');
      });
      final failSource = buildSource(
        _enrichConfig({
          'url': r'https://api.demo.test/enrich/${songId}',
          'durationPath': 'data.duration',
        }),
        transport: failTransport,
      );
      expect(await failSource.enrichDuration(_song()), isNull);
    });
  });
}
