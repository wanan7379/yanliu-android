import 'gateway_cancel_token.dart';

class GatewayRequest {
  const GatewayRequest({
    required this.url,
    this.method = 'GET',
    this.sourceId,
    this.headers = const {},
    this.queryParameters = const {},
    this.body,
    this.contentType,
    this.timeout = const Duration(seconds: 15),
    this.maxRetries = 0,
    this.retryDelay = const Duration(milliseconds: 300),
    this.idempotent,
    this.followRedirects = true,
    this.cancelToken,
  });

  final String url;
  final String method;
  final String? sourceId;
  final Map<String, String> headers;
  final Map<String, String> queryParameters;
  final String? body;
  final String? contentType;
  final Duration timeout;
  final int maxRetries;
  final Duration retryDelay;
  final bool? idempotent;
  final bool followRedirects;
  final GatewayCancelToken? cancelToken;

  bool get isIdempotent {
    final override = idempotent;
    if (override != null) {
      return override;
    }
    final upper = method.toUpperCase();
    return upper == 'GET' || upper == 'HEAD';
  }
}

class GatewayResponse {
  const GatewayResponse({
    required this.statusCode,
    required this.headers,
    required this.body,
    required this.uri,
    required this.duration,
  });

  final int statusCode;
  final Map<String, List<String>> headers;
  final String body;
  final Uri uri;
  final Duration duration;

  bool get isSuccess => statusCode >= 200 && statusCode < 300;

  String? header(String name) {
    final values = headers[name.toLowerCase()];
    if (values == null || values.isEmpty) {
      return null;
    }
    return values.join(', ');
  }

  List<String> headerValues(String name) => headers[name.toLowerCase()] ?? const [];
}
