import 'dart:convert';
import 'dart:math';

import 'package:yanting/core/logging/redacting_logger.dart';
import 'package:yanting/core/network/cookie_jar.dart';
import 'package:yanting/core/network/gateway_clock.dart';
import 'package:yanting/core/network/gateway_transport.dart';
import 'package:yanting/core/network/request_gateway.dart';
import 'package:yanting/core/storage/settings_repository.dart';
import 'package:yanting/data/sources/engine/declarative_source.dart';
import 'package:yanting/data/sources/engine/signer.dart';
import 'package:yanting/data/sources/engine/source_config.dart';
import 'package:yanting/data/sources/engine/source_config_parser.dart';

class FakeClock implements GatewayClock {
  FakeClock([DateTime? start])
      : _now = start ?? DateTime.utc(2027, 1, 2, 12, 0, 0);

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

typedef FakeHandler = Future<GatewayTransportResponse> Function(
  GatewayTransportRequest request,
);

class FakeTransport implements GatewayTransport {
  FakeTransport(this.handler);

  final FakeHandler handler;
  final List<GatewayTransportRequest> requests = [];
  bool closed = false;

  @override
  Future<GatewayTransportResponse> send(GatewayTransportRequest request) {
    requests.add(request);
    return handler(request);
  }

  @override
  void close() {
    closed = true;
  }
}

GatewayTransportResponse fakeResponse(
  int status, {
  String body = '',
  Map<String, List<String>> headers = const {},
  Uri? uri,
  Uri? fallbackUri,
}) {
  return GatewayTransportResponse(
    statusCode: status,
    headers: headers,
    body: body,
    uri: uri ?? fallbackUri ?? Uri.parse('https://example.test/'),
  );
}

const AppSettings testSettings = AppSettings(
  concurrency: 16,
  sameHostIntervalMs: 30,
  bilibiliIntervalMs: 60,
);

RequestGateway testGateway(
  FakeTransport transport, {
  FakeClock? clock,
  RedactingLogger? logger,
  SourceCookieJar? cookieJar,
}) {
  return RequestGateway(
    transport: transport,
    cookieJar: cookieJar,
    clock: clock ?? FakeClock(),
    settings: testSettings,
    logger: logger,
  );
}

Map<String, dynamic> configMapFrom(Object raw) {
  return jsonDecode(jsonEncode(raw)) as Map<String, dynamic>;
}

SourceConfig parseConfig(Object raw) {
  return SourceConfigParser.parse(configMapFrom(raw));
}

DeclarativeSource buildSource(
  Object raw, {
  required FakeTransport transport,
  FakeClock? clock,
  RedactingLogger? logger,
  Random? random,
  String Function()? uuidGenerator,
  SourceCookieJar? cookieJar,
  WbiKeyProvider? wbiKeyProvider,
}) {
  final effectiveClock = clock ?? FakeClock();
  final gateway = testGateway(
    transport,
    clock: effectiveClock,
    logger: logger,
    cookieJar: cookieJar,
  );
  return DeclarativeSource(
    config: parseConfig(raw),
    gateway: gateway,
    logger: logger,
    clock: effectiveClock,
    random: random,
    uuidGenerator: uuidGenerator,
    wbiKeyProvider: wbiKeyProvider,
  );
}

Map<String, dynamic> minimalJsonSearchConfig({
  String id = 'demo',
  Map<String, dynamic>? searchExtra,
  Map<String, dynamic>? stream,
  Map<String, dynamic>? extraTop,
}) {
  final search = <String, dynamic>{
    'url': 'https://api.demo.test/search',
    'listPath': 'data.list',
    'fields': <String, dynamic>{
      'id': 'id',
      'title': 'name',
    },
  };
  if (searchExtra != null) {
    search.addAll(searchExtra);
  }
  return <String, dynamic>{
    'id': id,
    'search': search,
    'stream': ?stream,
    ...?extraTop,
  };
}
