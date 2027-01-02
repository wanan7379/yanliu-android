import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';
import 'package:yanting/core/logging/redacting_logger.dart';
import 'package:yanting/core/network/gateway_cancel_token.dart';
import 'package:yanting/domain/entities/quality.dart';
import 'package:yanting/domain/entities/song.dart';

import 'test_support.dart';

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

bool _hasLog(InMemoryLogSink sink, LogLevel level, String contains) {
  return sink.entries.any(
    (entry) =>
        entry.level == level &&
        entry.tag == 'source' &&
        entry.message.contains(contains),
  );
}

Map<String, dynamic> _streamConfig(Map<String, dynamic> stream) {
  return minimalJsonSearchConfig(stream: stream);
}

Song _song({
  String id = 's1',
  String title = '晴天',
  String artist = '周杰伦',
  String extra = '',
  int durationMs = 0,
}) {
  return Song(
    id: id,
    sourceId: 'demo',
    title: title,
    artist: artist,
    extra: extra,
    durationMs: durationMs,
  );
}

void main() {
  group('live 与 direct', () {
    test('live 前缀命中直接拼 songIdBare 且不发请求', () async {
      final transport = FakeTransport((request) async {
        throw StateError('不应发请求');
      });
      final source = buildSource(
        _streamConfig({
          'direct': r'https://cdn.demo.test/${songId}.mp3',
          'live': {
            'url': r'https://live.demo.test/${songIdBare}.m3u8',
            'prefix': 'live:',
            'quality': 'standard',
            'format': 'aac',
            'headers': {'X-Live': '1', 'X-Title': r'${title}'},
          },
        }),
        transport: transport,
      );
      final info = await source.resolveStream(
        _song(id: 's1', title: '晴天', extra: 'live:339'),
      );
      expect(info, isNotNull);
      expect(info!.url, 'https://live.demo.test/339.m3u8');
      expect(info.quality, Quality.standard);
      expect(info.format, 'aac');
      expect(info.headers, {'X-Live': '1', 'X-Title': '晴天'});
      expect(transport.requests, isEmpty);
    });

    test('direct 模板、extra 变量与流地址推导格式与音质', () async {
      final transport = FakeTransport((request) async => fakeResponse(200));
      final source = buildSource(
        _streamConfig({
          'direct':
              r'https://cdn.demo.test/audio/${songId}/track.flac?k=${extra.kind}',
          'quality': 'HIGH',
          'format': 'mp3',
          'headers': {
            'Referer': 'https://ref.demo.test/',
            'User-Agent': 'UA1',
            'X-Song': r'${songId}',
          },
          'playHeaders': {'User-Agent': 'PLAY', 'X-Play': 'yes'},
          'playHeadersOff': {
            'CDN.DEMO.TEST': ['user-agent'],
          },
          'formatFromUrl': true,
          'qualityFromUrl': true,
        }),
        transport: transport,
      );
      final info = await source.resolveStream(
        _song(id: 's7', extra: '{"kind":"flac","hash":"h9"}'),
      );
      expect(info!.url, 'https://cdn.demo.test/audio/s7/track.flac?k=flac');
      expect(info.format, 'flac');
      expect(info.quality, Quality.lossless);
      expect(info.headers, {
        'Referer': 'https://ref.demo.test/',
        'X-Song': 's7',
      });
      expect(info.headers.containsKey('User-Agent'), isFalse);
      expect(info.headers.containsKey('X-Play'), isFalse);
      expect(transport.requests, isEmpty);
    });

    test('direct 的 mp3、m4a、ogg 与空地址', () async {
      final transport = FakeTransport((request) async => fakeResponse(200));
      final source = buildSource(
        _streamConfig({
          'direct': r'https://cdn.demo.test/${extra.file}',
          'quality': 'EXHIGH',
          'format': 'mp3',
          'formatFromUrl': true,
          'qualityFromUrl': true,
        }),
        transport: transport,
      );
      final mp3 = await source.resolveStream(_song(extra: '{"file":"a.mp3"}'));
      expect(mp3!.format, 'mp3');
      expect(mp3.quality, Quality.high);

      final m4a = await source.resolveStream(_song(extra: '{"file":"a.m4a"}'));
      expect(m4a!.format, 'm4a');
      expect(m4a.quality, Quality.high);

      final ogg = await source.resolveStream(_song(extra: '{"file":"a.ogg"}'));
      expect(ogg!.format, 'ogg');
      expect(ogg.quality, Quality.exhigh);

      final emptySource = buildSource(
        _streamConfig({'direct': r'${extra}'}),
        transport: transport,
      );
      expect(await emptySource.resolveStream(_song(extra: '')), isNull);
    });
  });

  group('单档取流', () {
    test('stream.params、urlPath 候选、formatFrom 与 sizeFrom', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({
            'data': {
              'url': 'https://cdn.demo.test/a.mp3',
              'type': 'flac',
              'size': '8.01 MB',
            },
          }),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'params': {'id': r'${songId}', 'q': r'${extra.q}'},
          'urlPath': 'data.alt|data.url',
          'formatFrom': 'data.type',
          'sizeFrom': 'data.size',
          'quality': 'EXHIGH',
          'format': 'mp3',
        }),
        transport: transport,
      );
      final info = await source.resolveStream(
        _song(id: 's1', extra: '{"q":"kw"}'),
      );
      expect(info!.url, 'https://cdn.demo.test/a.mp3');
      expect(info.quality, Quality.exhigh);
      expect(info.format, 'flac');
      expect(info.sizeBytes, 8399093);
      final request = transport.requests.single;
      expect(request.uri.path, '/stream');
      expect(request.uri.queryParameters['id'], 's1');
      expect(request.uri.queryParameters['q'], 'kw');
    });

    test('replace 后要求 http 开头，否则告警并返回 null', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      var url = 'http://cdn.demo.test/old/a.mp3';
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: jsonEncode({'data': {'url': url}}));
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'replace': [
            ['http://', 'https://'],
            ['/old/', '/new/'],
          ],
        }),
        transport: transport,
        logger: logger,
      );
      final info = await source.resolveStream(_song());
      expect(info!.url, 'https://cdn.demo.test/new/a.mp3');

      url = '/relative/a.mp3';
      expect(await source.resolveStream(_song()), isNull);
      expect(_hasLog(sink, LogLevel.warning, '取流地址不是 http'), isTrue);
    });

    test('非 JSON 响应与缺字段告警并返回 null', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        final c = request.uri.queryParameters['case'];
        if (c == 'notjson') {
          return fakeResponse(200, body: 'oops');
        }
        return fakeResponse(
          200,
          body: jsonEncode(<String, dynamic>{
            'data': <String, dynamic>{},
          }),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'params': {'case': r'${extra.case}'},
          'urlPath': 'data.url',
        }),
        transport: transport,
        logger: logger,
      );
      expect(
        await source.resolveStream(_song(extra: '{"case":"notjson"}')),
        isNull,
      );
      expect(_hasLog(sink, LogLevel.warning, '取流响应不是 JSON'), isTrue);
      expect(
        await source.resolveStream(_song(extra: '{"case":"empty"}')),
        isNull,
      );
      expect(_hasLog(sink, LogLevel.warning, '取流未拿到直链'), isTrue);
    });

    test('stream 缺少 urlPath 时告警并返回 null', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'url': 'https://cdn.demo.test/a.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({'url': 'https://api.demo.test/stream'}),
        transport: transport,
        logger: logger,
      );
      expect(await source.resolveStream(_song()), isNull);
      expect(
        _hasLog(sink, LogLevel.warning, '取流未拿到直链（urlPath=）'),
        isTrue,
      );
      expect(transport.requests, hasLength(1));
    });
  });

  group('tiers 排序与过滤', () {
    test('默认按 stream.quality 过滤高档并保持声明顺序', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({
            'data': {
              'standard': 'https://cdn.demo.test/standard.mp3',
              'high': 'https://cdn.demo.test/high.mp3',
              'exhigh': 'https://cdn.demo.test/exhigh.mp3',
              'lossless': 'https://cdn.demo.test/lossless.flac',
            },
          }),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'quality': 'EXHIGH',
          'tiers': [
            {
              'quality': 'STANDARD',
              'params': {'level': 'standard'},
              'urlPath': 'data.standard',
            },
            {
              'quality': 'HIGH',
              'params': {'level': 'high'},
              'urlPath': 'data.high',
            },
            {
              'quality': 'EXHIGH',
              'params': {'level': 'exhigh'},
              'urlPath': 'data.exhigh',
            },
            {
              'quality': 'LOSSLESS',
              'params': {'level': 'lossless'},
              'urlPath': 'data.lossless',
            },
          ],
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info!.quality, Quality.standard);
      expect(info.url, 'https://cdn.demo.test/standard.mp3');
      expect(transport.requests, hasLength(1));
      expect(
        transport.requests.single.uri.queryParameters['level'],
        'standard',
      );
    });

    test('preferredQuality 仅尝试低/同档并按声明顺序回落', () async {
      final transport = FakeTransport((request) async {
        final level = request.uri.queryParameters['level'];
        if (level == 'standard') {
          return fakeResponse(
            200,
            body: jsonEncode(<String, dynamic>{
              'data': <String, dynamic>{},
            }),
          );
        }
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'high': 'https://cdn.demo.test/high.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'quality': 'EXHIGH',
          'tiers': [
            {
              'quality': 'STANDARD',
              'params': {'level': 'standard'},
              'urlPath': 'data.standard',
            },
            {
              'quality': 'HIGH',
              'params': {'level': 'high'},
              'urlPath': 'data.high',
            },
            {
              'quality': 'EXHIGH',
              'params': {'level': 'exhigh'},
              'urlPath': 'data.exhigh',
            },
            {
              'quality': 'LOSSLESS',
              'params': {'level': 'lossless'},
              'urlPath': 'data.lossless',
            },
          ],
        }),
        transport: transport,
      );
      final info = await source.resolveStream(
        _song(),
        preferredQuality: Quality.high,
      );
      expect(info!.quality, Quality.high);
      expect(info.url, 'https://cdn.demo.test/high.mp3');
      expect(
        transport.requests.map((r) => r.uri.queryParameters['level']),
        ['standard', 'high'],
      );
    });

    test('low 档为空时取最后一档', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'exhigh': 'https://cdn.demo.test/exhigh.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'quality': 'EXHIGH',
          'tiers': [
            {
              'quality': 'HIGH',
              'params': {'level': 'high'},
              'urlPath': 'data.high',
            },
            {
              'quality': 'EXHIGH',
              'params': {'level': 'exhigh'},
              'urlPath': 'data.exhigh',
            },
          ],
        }),
        transport: transport,
      );
      final info = await source.resolveStream(
        _song(),
        preferredQuality: Quality.standard,
      );
      expect(info!.quality, Quality.exhigh);
      expect(transport.requests, hasLength(1));
      expect(
        transport.requests.single.uri.queryParameters['level'],
        'exhigh',
      );
    });

    test('tryAllTiers 追加高档直到成功', () async {
      final transport = FakeTransport((request) async {
        final level = request.uri.queryParameters['level'];
        if (level == 'exhigh') {
          return fakeResponse(
            200,
            body: jsonEncode({
              'data': {'exhigh': 'https://cdn.demo.test/exhigh.mp3'},
            }),
          );
        }
        return fakeResponse(
          200,
          body: jsonEncode(<String, dynamic>{
            'data': <String, dynamic>{},
          }),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'quality': 'EXHIGH',
          'tryAllTiers': true,
          'tiers': [
            {
              'quality': 'STANDARD',
              'params': {'level': 'standard'},
              'urlPath': 'data.standard',
            },
            {
              'quality': 'HIGH',
              'params': {'level': 'high'},
              'urlPath': 'data.high',
            },
            {
              'quality': 'EXHIGH',
              'params': {'level': 'exhigh'},
              'urlPath': 'data.exhigh',
            },
            {
              'quality': 'LOSSLESS',
              'params': {'level': 'lossless'},
              'urlPath': 'data.lossless',
            },
          ],
        }),
        transport: transport,
      );
      final info = await source.resolveStream(
        _song(),
        preferredQuality: Quality.high,
      );
      expect(info!.quality, Quality.exhigh);
      expect(
        transport.requests.map((r) => r.uri.queryParameters['level']),
        ['standard', 'high', 'exhigh'],
      );
    });

    test('tier.params 模板、自动带 stream.params 与空参数跳过日志', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'url': 'https://cdn.demo.test/a.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'quality': 'HIGH',
          'params': {'id': r'${songId}', 'fmt': 'mp3'},
          'tiers': [
            {
              'quality': 'HIGH',
              'params': {'level': 'high', 'hash': r'${extra.hash}'},
              'urlPath': 'data.url',
            },
            {
              'quality': 'STANDARD',
              'params': {'level': 'standard', 'hash': 'h-static'},
              'urlPath': 'data.url',
            },
          ],
        }),
        transport: transport,
        logger: logger,
      );
      final info = await source.resolveStream(_song(extra: '{"hash":""}'));
      expect(info!.quality, Quality.standard);
      expect(transport.requests, hasLength(1));
      final query = transport.requests.single.uri.queryParameters;
      expect(query['id'], 's1');
      expect(query['fmt'], 'mp3');
      expect(query['level'], 'standard');
      expect(query['hash'], 'h-static');
      expect(
        _hasLog(sink, LogLevel.info, '跳过 HIGH 档：hash 为空'),
        isTrue,
      );
    });

    test('同请求缓存响应，不同 tier.urlPath 复用同一次请求', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'std': 'https://cdn.demo.test/std.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'params': {'id': r'${songId}'},
          'quality': 'HIGH',
          'tiers': [
            {'quality': 'HIGH', 'urlPath': 'data.sq'},
            {'quality': 'STANDARD', 'urlPath': 'data.std'},
          ],
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info!.quality, Quality.standard);
      expect(info.url, 'https://cdn.demo.test/std.mp3');
      expect(transport.requests, hasLength(1));
      expect(transport.requests.single.uri.queryParameters['id'], 's1');
    });
  });

  group('match 与 follow', () {
    test('match 优先于 urlPath，无分组取 group 0', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: 'raw prefix https://cdn.demo.test/match.mp3 suffix',
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'match': r'https://[^"\s]+\.mp3',
          'urlPath': 'data.url',
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info!.url, 'https://cdn.demo.test/match.mp3');
    });

    test('多段 match 全部命中后按 join 拼接', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: 'part=https://cdn.demo.test/a.mp3; id=42;',
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'match': [r'part=([^;]+)', r'id=(\d+)'],
          'join': '?id=',
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info!.url, 'https://cdn.demo.test/a.mp3?id=42');
    });

    test('任一段 match 缺失时整档失败', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: 'part=https://cdn.demo.test/a.mp3;');
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'match': [r'part=([^;]+)', r'id=(\d+)'],
          'join': '?id=',
        }),
        transport: transport,
      );
      expect(await source.resolveStream(_song()), isNull);
    });

    test('match 正则恒开启 dotAll 与 multiLine', () async {
      final dotAllTransport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: 'BEGIN\nfirst line\nhttps://cdn.demo.test/a.mp3\nEND',
        );
      });
      final dotAllSource = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'match': r'BEGIN.*?(https://\S+\.mp3)',
        }),
        transport: dotAllTransport,
      );
      expect(
        (await dotAllSource.resolveStream(_song()))!.url,
        'https://cdn.demo.test/a.mp3',
      );

      final multiLineTransport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: 'id=1\nurl=https://cdn.demo.test/a.mp3\n',
        );
      });
      final multiLineSource = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'match': r'^url=([^\n]+)$',
        }),
        transport: multiLineTransport,
      );
      expect(
        (await multiLineSource.resolveStream(_song()))!.url,
        'https://cdn.demo.test/a.mp3',
      );
    });

    test('follow 使用最终 URI 并自动带 Range', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          uri: Uri.parse('https://cdn.demo.test/final.mp3'),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://shell.demo.test/redirect',
          'follow': true,
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info!.url, 'https://cdn.demo.test/final.mp3');
      expect(transport.requests.single.headers['Range'], 'bytes=0-1');
    });

    test('follow 已有 Range 时不覆盖', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          uri: Uri.parse('https://cdn.demo.test/final.mp3'),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://shell.demo.test/redirect',
          'follow': true,
          'headers': {'range': 'bytes=5-10'},
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info!.url, 'https://cdn.demo.test/final.mp3');
      expect(transport.requests.single.headers['range'], 'bytes=5-10');
      expect(transport.requests.single.headers.containsKey('Range'), isFalse);
    });

    test('follow 落到 followNotHost 时告警跳过', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          uri: Uri.parse('https://shell.demo.test/blocked.mp3'),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://shell.demo.test/redirect',
          'follow': true,
          'followNotHost': 'shell.demo.test',
        }),
        transport: transport,
        logger: logger,
      );
      expect(await source.resolveStream(_song()), isNull);
      expect(
        _hasLog(sink, LogLevel.warning, 'follow 未离开壳站'),
        isTrue,
      );
    });
  });

  group('prepare 前置请求', () {
    test('POST form 体、thenPath 解转义取变量并注入 stream 请求', () async {
      final transport = FakeTransport((request) async {
        if (request.uri.path == '/prepare/s1') {
          return fakeResponse(
            200,
            body: r'{"info":"{\\u0022playId\\u0022:\\u0022P77\\u0022}"}',
          );
        }
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'url': 'https://cdn.demo.test/p.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'params': {'id': r'${songId}', 'pid': r'${p.playId}'},
          'urlPath': 'data.url',
          'prepare': {
            'url': r'https://api.demo.test/prepare/${songId}',
            'method': 'POST',
            'headers': {'X-Prep': '1'},
            'body': {'id': r'${songId}', 'csrf': 'c1'},
            'take': {
              'playId': {'path': 'info', 'thenPath': 'playId'},
            },
          },
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song(id: 's1'));
      expect(info!.url, 'https://cdn.demo.test/p.mp3');
      expect(transport.requests, hasLength(2));
      final prep = transport.requests[0];
      expect(prep.method, 'POST');
      expect(prep.uri.path, '/prepare/s1');
      expect(prep.headers['X-Prep'], '1');
      expect(prep.contentType, 'application/x-www-form-urlencoded');
      expect(prep.body, 'id=s1&csrf=c1');
      final streamRequest = transport.requests[1];
      expect(streamRequest.uri.queryParameters['id'], 's1');
      expect(streamRequest.uri.queryParameters['pid'], 'P77');
    });

    test('prepare 缺字段记录 warning 并返回 null', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        return fakeResponse(200, body: jsonEncode({'info': 'nope'}));
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'prepare': {
            'url': 'https://api.demo.test/prepare',
            'take': {
              'playId': {'path': 'missing', 'required': true},
            },
          },
        }),
        transport: transport,
        logger: logger,
      );
      expect(await source.resolveStream(_song()), isNull);
      expect(transport.requests, hasLength(1));
      expect(_hasLog(sink, LogLevel.warning, '前置请求缺字段：playId'), isTrue);
    });

    test('prepare HTTP 失败返回 null 且不影响后续搜索', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        if (request.uri.path == '/prepare') {
          return fakeResponse(500, body: 'oops');
        }
        if (request.uri.path == '/stream') {
          return fakeResponse(
            200,
            body: jsonEncode({
              'data': {'url': 'https://cdn.demo.test/a.mp3'},
            }),
          );
        }
        return fakeResponse(
          200,
          body: jsonEncode({
            'data': {
              'list': [
                {'id': 's1', 'name': '晴天'},
              ],
            },
          }),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'prepare': {
            'url': 'https://api.demo.test/prepare',
            'take': {'playId': 'playId'},
          },
        }),
        transport: transport,
        logger: logger,
      );
      expect(await source.resolveStream(_song()), isNull);
      expect(transport.requests, hasLength(1));
      expect(_hasLog(sink, LogLevel.warning, '前置请求失败'), isTrue);

      final songs = await source.search('晴天');
      expect(songs.single.id, 's1');
      expect(transport.requests, hasLength(2));
      expect(transport.requests.last.uri.path, '/search');
    });

    test('prepare.poll 暂未实现时告警返回 null', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        return fakeResponse(200);
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'prepare': {
            'url': 'https://api.demo.test/prepare',
            'poll': {'path': 'data.status', 'until': 'ok'},
          },
        }),
        transport: transport,
        logger: logger,
      );
      expect(await source.resolveStream(_song()), isNull);
      expect(transport.requests, isEmpty);
      expect(_hasLog(sink, LogLevel.warning, 'prepare.poll 暂未实现'), isTrue);
    });
  });

  group('playHeaders 与 playHeadersOff', () {
    test('tier 取流优先 playHeaders 并按 host 忽略大小写删头', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'url': 'https://cdn.demo.test/a.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'headers': {'User-Agent': 'baseUA', 'Referer': 'https://base.ref/'},
          'playHeaders': {
            'User-Agent': 'playUA',
            'X-Play': '1',
            'X-Song': r'${songId}',
          },
          'playHeadersOff': {
            'CDN.Demo.Test': ['user-agent'],
          },
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song(id: 's1'));
      expect(info!.headers, {'X-Play': '1', 'X-Song': 's1'});
    });

    test('无 playHeaders 时回落 stream.headers，host 不匹配不删头', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'url': 'https://media.demo.test/a.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'headers': {'Referer': 'https://base.ref/', 'User-Agent': 'baseUA'},
          'playHeadersOff': {
            'cdn.demo.test': ['User-Agent'],
          },
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info!.headers, {
        'Referer': 'https://base.ref/',
        'User-Agent': 'baseUA',
      });
    });
  });

  group('qualityBy、formatFrom 与 sizeFrom', () {
    Map<String, dynamic> configWith(Map<String, dynamic> extra) {
      return minimalJsonSearchConfig(
        stream: <String, dynamic>{
          'url': 'https://api.demo.test/stream',
          'params': {'case': r'${extra.case}'},
          'quality': 'EXHIGH',
          'format': 'mp3',
          'urlPath': 'data.url',
          'formatFrom': 'data.fmt',
          'sizeFrom': 'data.size',
          'qualityBy': [
            {
              'path': 'data.q1',
              'quality': 'LOSSLESS',
              'equals': 'SQ',
              'min': 1,
            },
            {'path': 'data.q2', 'quality': 'EXHIGH', 'contains': 'exh'},
            {'path': 'data.q3', 'quality': 'HIGH', 'min': 128},
            {'path': 'data.q4', 'quality': 'HIRES', 'min': 100.5},
          ],
          'tiers': [
            {'quality': 'STANDARD', 'urlPath': 'data.url'},
          ],
          ...extra,
        },
      );
    }

    test('qualityBy 规则、等于优先于 min、未命中回落档位音质', () async {
      final transport = FakeTransport((request) async {
        final c = request.uri.queryParameters['case'];
        final data = <String, Object?>{
          'url': 'https://cdn.demo.test/a.mp3',
        };
        switch (c) {
          case 'eqmismatch':
            data['q1'] = '999';
            data['q3'] = '320';
            break;
          case 'equals':
            data['q1'] = 'sq';
            data['q2'] = 'eXh';
            data['q3'] = 320;
            break;
          case 'contains':
            data['q1'] = 'no';
            data['q2'] = 'XXeXhYY';
            break;
          case 'minint':
            data['q3'] = 256;
            break;
          case 'mindouble':
            data['q4'] = '100.5';
            break;
        }
        return fakeResponse(200, body: jsonEncode({'data': data}));
      });
      final source = buildSource(configWith(const {}), transport: transport);

      final eqMismatch = await source.resolveStream(
        _song(extra: '{"case":"eqmismatch"}'),
      );
      expect(eqMismatch!.quality, Quality.high);

      final equals = await source.resolveStream(
        _song(extra: '{"case":"equals"}'),
      );
      expect(equals!.quality, Quality.lossless);

      final contains = await source.resolveStream(
        _song(extra: '{"case":"contains"}'),
      );
      expect(contains!.quality, Quality.exhigh);

      final minInt = await source.resolveStream(
        _song(extra: '{"case":"minint"}'),
      );
      expect(minInt!.quality, Quality.high);

      final minDouble = await source.resolveStream(
        _song(extra: '{"case":"mindouble"}'),
      );
      expect(minDouble!.quality, Quality.hires);

      final none = await source.resolveStream(
        _song(extra: '{"case":"none"}'),
      );
      expect(none!.quality, Quality.standard);
    });

    test('formatFrom 与 sizeFrom 解析，tier 覆盖优先于 stream', () async {
      final transport = FakeTransport((request) async {
        final c = request.uri.queryParameters['case'];
        final data = <String, Object?>{
          'url': 'https://cdn.demo.test/a.mp3',
        };
        if (c == 'fmt') {
          data['fmt'] = 'flac';
          data['size'] = '8.01 MB';
        } else if (c == 'bytes') {
          data['size'] = 12345;
        } else if (c == 'tierfmt') {
          data['fmt'] = 'ogg';
          data['tierFmt'] = 'aac';
          data['size'] = '1 KB';
          data['tierSize'] = '2 KB';
        }
        return fakeResponse(200, body: jsonEncode({'data': data}));
      });
      final source = buildSource(configWith(const {}), transport: transport);

      final fmt = await source.resolveStream(_song(extra: '{"case":"fmt"}'));
      expect(fmt!.format, 'flac');
      expect(fmt.sizeBytes, 8399093);

      final bytes = await source.resolveStream(
        _song(extra: '{"case":"bytes"}'),
      );
      expect(bytes!.format, 'mp3');
      expect(bytes.sizeBytes, 12345);

      final tierSource = buildSource(
        configWith({
          'tiers': [
            {
              'quality': 'STANDARD',
              'urlPath': 'data.url',
              'formatFrom': 'data.tierFmt',
              'sizeFrom': 'data.tierSize',
            },
          ],
        }),
        transport: transport,
      );
      final tier = await tierSource.resolveStream(
        _song(extra: '{"case":"tierfmt"}'),
      );
      expect(tier!.format, 'aac');
      expect(tier.sizeBytes, 2048);
      expect(tier.quality, Quality.standard);
    });

    test('formatFrom 缺失时回落 formatFromUrl 与默认 format', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({
            'data': {'url': 'https://cdn.demo.test/a.flac'},
          }),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'format': 'mp3',
          'formatFrom': 'data.fmt',
          'formatFromUrl': true,
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info!.format, 'flac');
      expect(info.quality, Quality.exhigh);
    });
  });

  group('probe 探活', () {
    test('direct probe 带 Range，200 与 416 视为存活', () async {
      final okTransport = FakeTransport((request) async => fakeResponse(200));
      final okSource = buildSource(
        _streamConfig({
          'direct': 'https://cdn.demo.test/a.mp3',
          'probe': true,
        }),
        transport: okTransport,
      );
      final ok = await okSource.resolveStream(_song());
      expect(ok!.url, 'https://cdn.demo.test/a.mp3');
      expect(okTransport.requests, hasLength(1));
      expect(okTransport.requests.single.headers['Range'], 'bytes=0-0');

      final rangeTransport = FakeTransport((request) async {
        return fakeResponse(416);
      });
      final rangeSource = buildSource(
        _streamConfig({
          'direct': 'https://cdn.demo.test/a.mp3',
          'probe': true,
        }),
        transport: rangeTransport,
      );
      expect(await rangeSource.resolveStream(_song()), isNotNull);
    });

    test('direct probe 404 视为失败返回 null', () async {
      final transport = FakeTransport((request) async => fakeResponse(404));
      final source = buildSource(
        _streamConfig({
          'direct': 'https://cdn.demo.test/a.mp3',
          'probe': true,
        }),
        transport: transport,
      );
      expect(await source.resolveStream(_song()), isNull);
    });

    test('tier probe 用 GET Range bytes=0-0', () async {
      final transport = FakeTransport((request) async {
        if (request.uri.path == '/stream') {
          return fakeResponse(
            200,
            body: jsonEncode({
              'data': {'url': 'https://cdn.demo.test/a.mp3'},
            }),
          );
        }
        return fakeResponse(200);
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'probe': true,
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info, isNotNull);
      expect(transport.requests, hasLength(2));
      final probe = transport.requests[1];
      expect(probe.uri.toString(), 'https://cdn.demo.test/a.mp3');
      expect(probe.method, 'GET');
      expect(probe.headers['Range'], 'bytes=0-0');
    });

    test('tier probe 404 视为失败并告警', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        if (request.uri.path == '/stream') {
          return fakeResponse(
            200,
            body: jsonEncode({
              'data': {'url': 'https://cdn.demo.test/a.mp3'},
            }),
          );
        }
        return fakeResponse(404);
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'probe': true,
        }),
        transport: transport,
        logger: logger,
      );
      expect(await source.resolveStream(_song()), isNull);
      expect(_hasLog(sink, LogLevel.warning, '直链探活失败（EXHIGH）'), isTrue);
    });

    test('POST 取流不 probe', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'url': 'https://cdn.demo.test/a.mp3'}}),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'method': 'POST',
          'urlPath': 'data.url',
          'probe': true,
        }),
        transport: transport,
      );
      final info = await source.resolveStream(_song());
      expect(info, isNotNull);
      expect(transport.requests, hasLength(1));
    });
  });

  group('取流错误与取消', () {
    test('某档请求失败记录 lastError 并继续下一档', () async {
      final sink = InMemoryLogSink();
      final logger = RedactingLogger(sink: sink);
      final transport = FakeTransport((request) async {
        final level = request.uri.queryParameters['level'];
        if (level == 'high') {
          return fakeResponse(500, body: 'boom');
        }
        return fakeResponse(
          200,
          body: jsonEncode({
            'data': {'url': 'https://cdn.demo.test/std.mp3'},
          }),
        );
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'quality': 'HIGH',
          'tiers': [
            {
              'quality': 'HIGH',
              'params': {'level': 'high'},
              'urlPath': 'data.url',
            },
            {
              'quality': 'STANDARD',
              'params': {'level': 'standard'},
              'urlPath': 'data.url',
            },
          ],
        }),
        transport: transport,
        logger: logger,
      );
      final info = await source.resolveStream(_song());
      expect(info!.quality, Quality.standard);
      expect(info.url, 'https://cdn.demo.test/std.mp3');
      expect(transport.requests, hasLength(2));
      expect(_hasLog(sink, LogLevel.warning, '取流失败（HIGH）'), isTrue);
    });

    test('全部档失败抛出最后一次错误', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(500, body: 'boom');
      });
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'quality': 'HIGH',
          'tiers': [
            {
              'quality': 'HIGH',
              'params': {'level': 'high'},
              'urlPath': 'data.url',
            },
            {
              'quality': 'STANDARD',
              'params': {'level': 'standard'},
              'urlPath': 'data.url',
            },
          ],
        }),
        transport: transport,
      );
      await expectLater(
        source.resolveStream(_song()),
        _issue(IssueKind.network, statusCode: 500),
      );
      expect(transport.requests, hasLength(2));
    });

    test('取消令牌已取消时直接抛出 cancelled', () async {
      final transport = FakeTransport((request) async => fakeResponse(200));
      final source = buildSource(
        _streamConfig({
          'url': 'https://api.demo.test/stream',
          'urlPath': 'data.url',
          'tiers': [
            {
              'quality': 'EXHIGH',
              'params': {'level': 'exhigh'},
              'urlPath': 'data.url',
            },
            {
              'quality': 'STANDARD',
              'params': {'level': 'standard'},
              'urlPath': 'data.url',
            },
          ],
        }),
        transport: transport,
      );
      final token = GatewayCancelToken()..cancel();
      await expectLater(
        source.resolveStream(_song(), cancelToken: token),
        _issue(IssueKind.cancelled),
      );
      expect(transport.requests, isEmpty);
    });
  });
}
