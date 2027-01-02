import 'dart:typed_data';

import 'package:dio/dio.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/network/dio_gateway_transport.dart';
import 'package:yanting/core/network/gateway_cancel_token.dart';
import 'package:yanting/core/network/gateway_transport.dart';

class _FakeAdapter implements HttpClientAdapter {
  _FakeAdapter(this.onFetch);

  final Future<ResponseBody> Function(RequestOptions options) onFetch;

  @override
  Future<ResponseBody> fetch(
    RequestOptions options,
    Stream<Uint8List>? requestStream,
    Future<void>? cancelFuture,
  ) {
    return onFetch(options);
  }

  @override
  void close({bool force = false}) {}
}

void main() {
  test('DioGatewayTransport maps response status, body and headers', () async {
    RequestOptions? captured;
    final dio = Dio()
      ..httpClientAdapter = _FakeAdapter((options) async {
        captured = options;
        return ResponseBody.fromString(
          '{"code":0}',
          200,
          headers: {
            Headers.contentTypeHeader: ['application/json; charset=utf-8'],
            'set-cookie': ['sid=1; Path=/'],
          },
        );
      });
    final transport = DioGatewayTransport(dio: dio);

    final response = await transport.send(
      GatewayTransportRequest(
        method: 'GET',
        uri: Uri.parse('https://api.example.com/test?a=1'),
        headers: const {'X-Test': '1'},
        timeout: const Duration(seconds: 3),
        followRedirects: true,
      ),
    );

    expect(response.statusCode, 200);
    expect(response.body, '{"code":0}');
    expect(response.headers['set-cookie'], ['sid=1; Path=/']);
    expect(captured?.uri.toString(), 'https://api.example.com/test?a=1');
    expect(captured?.headers['X-Test'], '1');
    transport.close();
  });

  test('DioGatewayTransport reports cancelled token before sending', () async {
    var fetched = false;
    final dio = Dio()
      ..httpClientAdapter = _FakeAdapter((options) async {
        fetched = true;
        return ResponseBody.fromString('ok', 200);
      });
    final transport = DioGatewayTransport(dio: dio);
    final token = GatewayCancelToken()..cancel();

    await expectLater(
      transport.send(
        GatewayTransportRequest(
          method: 'GET',
          uri: Uri.parse('https://api.example.com/test'),
          headers: const {},
          timeout: const Duration(seconds: 3),
          followRedirects: true,
          cancelToken: token,
        ),
      ),
      throwsA(
        isA<GatewayTransportException>().having(
          (error) => error.kind,
          'kind',
          TransportFailureKind.cancelled,
        ),
      ),
    );
    expect(fetched, isFalse);
    transport.close();
  });
}
