import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';
import 'package:yanting/core/logging/redacting_logger.dart';
import 'package:yanting/core/network/gateway_cancel_token.dart';
import 'package:yanting/core/network/gateway_clock.dart';
import 'package:yanting/core/network/gateway_transport.dart';
import 'package:yanting/core/network/gateway_types.dart';
import 'package:yanting/core/network/request_gateway.dart';
import 'package:yanting/core/network/request_pacer.dart';
import 'package:yanting/core/network/source_identity.dart';
import 'package:yanting/core/storage/settings_repository.dart';

class _FakeClock implements GatewayClock {
  _FakeClock([DateTime? start]) : _now = start ?? DateTime.utc(2027, 1, 1, 12);

  DateTime _now;
  final List<Duration> sleeps = [];

  @override
  DateTime now() => _now;

  @override
  Future<void> sleep(Duration duration) async {
    sleeps.add(duration);
    _now = _now.add(duration);
  }

  void advance(Duration duration) {
    _now = _now.add(duration);
  }
}

typedef _Handler = Future<GatewayTransportResponse> Function(GatewayTransportRequest request);

class _FakeTransport implements GatewayTransport {
  _FakeTransport(this.handler);

  final _Handler handler;
  final List<GatewayTransportRequest> requests = [];
  int inFlight = 0;
  int maxInFlight = 0;
  bool closed = false;

  @override
  Future<GatewayTransportResponse> send(GatewayTransportRequest request) async {
    requests.add(request);
    inFlight++;
    if (inFlight > maxInFlight) {
      maxInFlight = inFlight;
    }
    try {
      return await handler(request);
    } finally {
      inFlight--;
    }
  }

  @override
  void close() {
    closed = true;
  }
}

class _FakeIdentityProvider implements SourceIdentityProvider {
  _FakeIdentityProvider(this.identities);

  final Map<String, SourceIdentity> identities;

  @override
  Future<SourceIdentity?> identityFor(String sourceId) async => identities[sourceId];
}

GatewayTransportResponse _response(
  int status, {
  String body = '',
  Map<String, List<String>> headers = const {},
  Uri? uri,
}) {
  return GatewayTransportResponse(
    statusCode: status,
    headers: headers,
    body: body,
    uri: uri ?? Uri.parse('https://example.com/'),
  );
}

const _testSettings = AppSettings(
  concurrency: 16,
  sameHostIntervalMs: 30,
  bilibiliIntervalMs: 60,
);

void main() {
  test('injects scoped identity and cookies, stores set-cookie per source', () async {
    final transport = _FakeTransport((request) async {
      if (request.uri.host == 'api.example.com' && request.uri.path == '/login') {
        return _response(
          200,
          body: '{"ok":true}',
          headers: {
            'Set-Cookie': ['sid=abc; Path=/; HttpOnly'],
            'X-Trace': ['t1'],
          },
          uri: request.uri,
        );
      }
      return _response(200, body: 'ok', uri: request.uri);
    });
    final identities = _FakeIdentityProvider({
      'source-a': const SourceIdentity(
        sourceId: 'source-a',
        headers: {'Authorization': 'Bearer secret-token', 'X-App': 'yanting'},
        allowedHosts: ['api.example.com', '.cdn.example.com'],
      ),
    });
    final gateway = RequestGateway(
      transport: transport,
      identityProvider: identities,
      settings: _testSettings,
      clock: _FakeClock(),
    );

    final first = await gateway.send(
      const GatewayRequest(
        url: 'https://api.example.com/login',
        sourceId: 'source-a',
        headers: {'X-App': 'custom'},
      ),
    );
    expect(first.statusCode, 200);
    expect(first.body, '{"ok":true}');
    expect(first.header('x-trace'), 't1');
    expect(first.headerValues('set-cookie'), ['sid=abc; Path=/; HttpOnly']);
    expect(transport.requests.first.headers['Authorization'], 'Bearer secret-token');
    expect(transport.requests.first.headers['X-App'], 'custom');

    await gateway.send(
      const GatewayRequest(
        url: 'https://api.example.com/next',
        sourceId: 'source-a',
      ),
    );
    final second = transport.requests.last;
    expect(second.headers['Cookie'], 'sid=abc');
    expect(second.headers['Authorization'], 'Bearer secret-token');

    await gateway.send(
      const GatewayRequest(
        url: 'https://evil.example.net/steal',
        sourceId: 'source-a',
      ),
    );
    final third = transport.requests.last;
    expect(third.headers.containsKey('Authorization'), isFalse);
    expect(third.headers.containsKey('Cookie'), isFalse);

    await gateway.send(
      const GatewayRequest(
        url: 'https://cdn.example.com/file',
        sourceId: 'source-a',
      ),
    );
    expect(transport.requests.last.headers['Authorization'], 'Bearer secret-token');

    await gateway.send(
      const GatewayRequest(
        url: 'https://api.example.com/next',
        sourceId: 'source-b',
        headers: {'Cookie': 'own=1'},
      ),
    );
    expect(transport.requests.last.headers['Cookie'], 'own=1');
    expect(transport.requests.last.headers.containsKey('Authorization'), isFalse);
  });

  test('logs redacted request metadata only', () async {
    final sink = InMemoryLogSink();
    final logger = RedactingLogger(sink: sink);
    final transport = _FakeTransport((request) async => _response(200, uri: request.uri));
    final gateway = RequestGateway(
      transport: transport,
      settings: _testSettings,
      clock: _FakeClock(),
      logger: logger,
    );

    await gateway.send(
      const GatewayRequest(
        url: 'https://api.example.com/search?token=topsecret&keyword=abc',
        sourceId: 'source-a',
        headers: {'Authorization': 'Bearer topsecret'},
      ),
    );

    expect(sink.entries, isNotEmpty);
    for (final entry in sink.entries) {
      expect(entry.message.contains('topsecret'), isFalse);
      expect(entry.message.contains('token='), isFalse);
      expect(entry.message.contains('Authorization'), isFalse);
    }
  });

  test('enforces same-host and bilibili pacing with configured intervals', () async {
    final clock = _FakeClock();
    final transport = _FakeTransport((request) async => _response(200, uri: request.uri));
    final gateway = RequestGateway(
      transport: transport,
      settings: const AppSettings(
        sameHostIntervalMs: 80,
        bilibiliIntervalMs: 240,
      ),
      clock: clock,
    );

    await gateway.send(const GatewayRequest(url: 'https://music.example.com/a'));
    expect(clock.sleeps, isEmpty);
    await gateway.send(const GatewayRequest(url: 'https://music.example.com/b'));
    expect(clock.sleeps, [const Duration(milliseconds: 80)]);

    clock.sleeps.clear();
    await gateway.send(const GatewayRequest(url: 'https://api.bilibili.com/x'));
    await gateway.send(const GatewayRequest(url: 'https://api.bilibili.com/y'));
    expect(clock.sleeps, [const Duration(milliseconds: 240)]);

    clock.sleeps.clear();
    await gateway.send(const GatewayRequest(url: 'https://www.bilibili.com/z'));
    await gateway.send(const GatewayRequest(url: 'https://www.bilibili.com/z2'));
    expect(clock.sleeps, [const Duration(milliseconds: 240)]);

    final before = clock.now();
    await gateway.send(const GatewayRequest(url: 'https://other.example.com/a'));
    await gateway.send(const GatewayRequest(url: 'https://other2.example.com/a'));
    expect(clock.now(), before);
  });

  test('limits global concurrency and releases permits', () async {
    final clock = _FakeClock();
    final completers = <Completer<GatewayTransportResponse>>[];
    final transport = _FakeTransport((request) {
      final completer = Completer<GatewayTransportResponse>();
      completers.add(completer);
      return completer.future;
    });
    final gateway = RequestGateway(
      transport: transport,
      settings: const AppSettings(concurrency: 16),
      clock: clock,
    );

    final futures = <Future<GatewayResponse>>[];
    for (var i = 0; i < 20; i++) {
      futures.add(
        gateway.send(
          GatewayRequest(url: 'https://host$i.example.com/data', cancelToken: GatewayCancelToken()),
        ),
      );
    }
    await Future<void>.delayed(Duration.zero);
    await Future<void>.delayed(Duration.zero);

    expect(transport.inFlight, 16);
    expect(completers.length, 16);

    for (var i = 0; i < 4; i++) {
      completers[i].complete(_response(200, uri: transport.requests[i].uri));
    }
    await Future<void>.delayed(Duration.zero);
    await Future<void>.delayed(Duration.zero);
    expect(completers.length, 20);

    for (var i = 4; i < 20; i++) {
      completers[i].complete(_response(200, uri: transport.requests[i].uri));
    }
    await Future.wait(futures);
    expect(transport.maxInFlight, 16);
    expect(completers.length, 20);
  });

  test('cancels queued and in-flight requests', () async {
    final transport = _FakeTransport((request) async {
      if (request.cancelToken != null) {
        await request.cancelToken!.whenCancelled;
        throw const GatewayTransportException(
          TransportFailureKind.cancelled,
          'cancelled',
        );
      }
      return _response(200, uri: request.uri);
    });
    final gateway = RequestGateway(
      transport: transport,
      settings: _testSettings,
      clock: _FakeClock(),
    );

    final preCancelled = GatewayCancelToken()..cancel();
    await expectLater(
      gateway.send(
        GatewayRequest(url: 'https://api.example.com/a', cancelToken: preCancelled),
      ),
      throwsA(
        isA<SourceIssue>().having((issue) => issue.kind, 'kind', IssueKind.cancelled),
      ),
    );
    expect(transport.requests, isEmpty);

    final token = GatewayCancelToken();
    final future = gateway.send(
      GatewayRequest(url: 'https://api.example.com/b', cancelToken: token),
    );
    await Future<void>.delayed(Duration.zero);
    token.cancel();
    await expectLater(
      future,
      throwsA(
        isA<SourceIssue>().having((issue) => issue.kind, 'kind', IssueKind.cancelled),
      ),
    );
  });

  test('retries only idempotent requests and recovers from transient errors', () async {
    var calls = 0;
    final clock = _FakeClock();
    final transport = _FakeTransport((request) async {
      calls++;
      if (calls <= 2) {
        throw const GatewayTransportException(
          TransportFailureKind.timeout,
          'timeout',
        );
      }
      return _response(200, body: 'done', uri: request.uri);
    });
    final gateway = RequestGateway(
      transport: transport,
      settings: _testSettings,
      clock: clock,
    );

    final response = await gateway.send(
      const GatewayRequest(
        url: 'https://api.example.com/retry',
        maxRetries: 2,
        retryDelay: Duration(milliseconds: 10),
      ),
    );
    expect(response.body, 'done');
    expect(transport.requests.length, 3);
    expect(clock.sleeps.where((d) => d == const Duration(milliseconds: 10)).length, 2);

    var postCalls = 0;
    final postTransport = _FakeTransport((request) async {
      postCalls++;
      throw const GatewayTransportException(
        TransportFailureKind.connection,
        'offline',
      );
    });
    final postGateway = RequestGateway(
      transport: postTransport,
      settings: _testSettings,
      clock: _FakeClock(),
    );
    await expectLater(
      postGateway.send(
        const GatewayRequest(
          url: 'https://api.example.com/submit',
          method: 'POST',
          maxRetries: 2,
          retryDelay: Duration(milliseconds: 10),
        ),
      ),
      throwsA(isA<SourceIssue>()),
    );
    expect(postCalls, 1);
  });

  test('retries server errors and maps status codes to issues', () async {
    var calls = 0;
    final transport = _FakeTransport((request) async {
      calls++;
      if (calls == 1) {
        return _response(503, uri: request.uri);
      }
      return _response(200, body: 'ok', uri: request.uri);
    });
    final gateway = RequestGateway(
      transport: transport,
      settings: _testSettings,
      clock: _FakeClock(),
    );
    final response = await gateway.send(
      const GatewayRequest(
        url: 'https://api.example.com/flaky',
        maxRetries: 1,
        retryDelay: Duration(milliseconds: 5),
      ),
    );
    expect(response.body, 'ok');
    expect(transport.requests.length, 2);

    final statusTransport = _FakeTransport((request) async {
      final path = request.uri.path;
      if (path == '/unauthorized') {
        return _response(401, uri: request.uri);
      }
      if (path == '/missing') {
        return _response(404, uri: request.uri);
      }
      return _response(400, uri: request.uri);
    });
    final statusGateway = RequestGateway(
      transport: statusTransport,
      settings: _testSettings,
      clock: _FakeClock(),
    );

    await expectLater(
      statusGateway.send(const GatewayRequest(url: 'https://api.example.com/unauthorized')),
      throwsA(
        isA<SourceIssue>()
            .having((issue) => issue.kind, 'kind', IssueKind.auth)
            .having((issue) => issue.statusCode, 'statusCode', 401),
      ),
    );
    await expectLater(
      statusGateway.send(const GatewayRequest(url: 'https://api.example.com/missing')),
      throwsA(
        isA<SourceIssue>()
            .having((issue) => issue.kind, 'kind', IssueKind.notFound)
            .having((issue) => issue.statusCode, 'statusCode', 404),
      ),
    );
    await expectLater(
      statusGateway.send(const GatewayRequest(url: 'https://api.example.com/bad')),
      throwsA(
        isA<SourceIssue>().having((issue) => issue.kind, 'kind', IssueKind.unknown),
      ),
    );
  });

  test('applies rate-limit cooldown per source and bilibili site family', () async {
    final clock = _FakeClock();
    final transport = _FakeTransport((request) async {
      if (request.uri.path == '/limited') {
        return _response(429, uri: request.uri);
      }
      return _response(200, body: 'ok', uri: request.uri);
    });
    final gateway = RequestGateway(
      transport: transport,
      settings: _testSettings,
      clock: clock,
      cooldownPolicy: const CooldownPolicy(
        rateLimitBaseCooldown: Duration(seconds: 30),
        maxCooldown: Duration(minutes: 5),
      ),
    );

    await expectLater(
      gateway.send(
        const GatewayRequest(
          url: 'https://api.example.com/limited',
          sourceId: 'source-a',
        ),
      ),
      throwsA(
        isA<SourceIssue>()
            .having((issue) => issue.kind, 'kind', IssueKind.rateLimited)
            .having((issue) => issue.statusCode, 'statusCode', 429),
      ),
    );
    expect(transport.requests.length, 1);

    await expectLater(
      gateway.send(
        const GatewayRequest(
          url: 'https://api.example.com/other',
          sourceId: 'source-a',
        ),
      ),
      throwsA(
        isA<SourceIssue>().having((issue) => issue.kind, 'kind', IssueKind.rateLimited),
      ),
    );
    expect(transport.requests.length, 1);

    clock.advance(const Duration(seconds: 31));
    await gateway.send(
      const GatewayRequest(
        url: 'https://api.example.com/other',
        sourceId: 'source-a',
      ),
    );
    expect(transport.requests.length, 2);

    final biliTransport = _FakeTransport((request) async {
      if (request.uri.path == '/limited') {
        return _response(429, uri: request.uri);
      }
      return _response(200, body: 'ok', uri: request.uri);
    });
    final biliGateway = RequestGateway(
      transport: biliTransport,
      settings: _testSettings,
      clock: clock,
    );
    await expectLater(
      biliGateway.send(
        const GatewayRequest(
          url: 'https://api.bilibili.com/limited',
          sourceId: 'bili-a',
        ),
      ),
      throwsA(isA<SourceIssue>()),
    );
    await expectLater(
      biliGateway.send(
        const GatewayRequest(
          url: 'https://www.bilibili.com/other',
          sourceId: 'bili-b',
        ),
      ),
      throwsA(
        isA<SourceIssue>().having((issue) => issue.kind, 'kind', IssueKind.rateLimited),
      ),
    );
    expect(biliTransport.requests.length, 1);
  });

  test('exponentially backs off repeated rate limits and cools down network failures', () async {
    final clock = _FakeClock();
    var rateLimitCalls = 0;
    final rateTransport = _FakeTransport((request) async {
      rateLimitCalls++;
      if (rateLimitCalls <= 2) {
        return _response(429, uri: request.uri);
      }
      return _response(200, body: 'ok', uri: request.uri);
    });
    final rateGateway = RequestGateway(
      transport: rateTransport,
      settings: _testSettings,
      clock: clock,
      cooldownPolicy: const CooldownPolicy(
        rateLimitBaseCooldown: Duration(seconds: 30),
        maxCooldown: Duration(minutes: 5),
      ),
    );

    await expectLater(
      rateGateway.send(const GatewayRequest(url: 'https://api.example.com/a')),
      throwsA(isA<SourceIssue>()),
    );
    clock.advance(const Duration(seconds: 31));
    await expectLater(
      rateGateway.send(const GatewayRequest(url: 'https://api.example.com/a')),
      throwsA(isA<SourceIssue>()),
    );
    clock.advance(const Duration(seconds: 59));
    await expectLater(
      rateGateway.send(const GatewayRequest(url: 'https://api.example.com/a')),
      throwsA(
        isA<SourceIssue>().having((issue) => issue.kind, 'kind', IssueKind.rateLimited),
      ),
    );
    expect(rateTransport.requests.length, 2);
    clock.advance(const Duration(seconds: 2));
    final ok = await rateGateway.send(const GatewayRequest(url: 'https://api.example.com/a'));
    expect(ok.body, 'ok');

    final networkTransport = _FakeTransport((request) async {
      throw const GatewayTransportException(TransportFailureKind.connection, 'offline');
    });
    final networkGateway = RequestGateway(
      transport: networkTransport,
      settings: _testSettings,
      clock: _FakeClock(),
      cooldownPolicy: const CooldownPolicy(
        networkFailureThreshold: 3,
        networkBaseCooldown: Duration(seconds: 10),
      ),
    );
    for (var i = 0; i < 3; i++) {
      await expectLater(
        networkGateway.send(const GatewayRequest(url: 'https://offline.example.com/a')),
        throwsA(isA<SourceIssue>()),
      );
    }
    expect(networkTransport.requests.length, 3);
    await expectLater(
      networkGateway.send(const GatewayRequest(url: 'https://offline.example.com/a')),
      throwsA(
        isA<SourceIssue>()
            .having((issue) => issue.kind, 'kind', IssueKind.network)
            .having((issue) => issue.retryable, 'retryable', isFalse),
      ),
    );
    expect(networkTransport.requests.length, 3);
  });
}
