import 'gateway_cancel_token.dart';

class GatewayTransportRequest {
  const GatewayTransportRequest({
    required this.method,
    required this.uri,
    required this.headers,
    required this.timeout,
    required this.followRedirects,
    this.body,
    this.contentType,
    this.cancelToken,
  });

  final String method;
  final Uri uri;
  final Map<String, String> headers;
  final String? body;
  final String? contentType;
  final Duration timeout;
  final bool followRedirects;
  final GatewayCancelToken? cancelToken;
}

class GatewayTransportResponse {
  const GatewayTransportResponse({
    required this.statusCode,
    required this.headers,
    required this.body,
    required this.uri,
  });

  final int statusCode;
  final Map<String, List<String>> headers;
  final String body;
  final Uri uri;
}

enum TransportFailureKind { timeout, cancelled, connection, unknown }

class GatewayTransportException implements Exception {
  const GatewayTransportException(this.kind, this.message, {this.cause});

  final TransportFailureKind kind;
  final String message;
  final Object? cause;

  @override
  String toString() => 'GatewayTransportException(${kind.name}): $message';
}

abstract interface class GatewayTransport {
  Future<GatewayTransportResponse> send(GatewayTransportRequest request);

  void close();
}
