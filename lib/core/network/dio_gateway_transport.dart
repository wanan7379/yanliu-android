import 'dart:async';
import 'dart:io';

import 'package:dio/dio.dart';

import 'gateway_transport.dart';

class DioGatewayTransport implements GatewayTransport {
  DioGatewayTransport({Dio? dio})
    : _dio =
          dio ??
          Dio(
            BaseOptions(
              connectTimeout: const Duration(seconds: 15),
              validateStatus: (_) => true,
              responseType: ResponseType.plain,
              followRedirects: true,
            ),
          );

  final Dio _dio;

  @override
  Future<GatewayTransportResponse> send(GatewayTransportRequest request) async {
    final dioCancel = CancelToken();
    final token = request.cancelToken;
    if (token != null) {
      if (token.isCancelled) {
        throw const GatewayTransportException(TransportFailureKind.cancelled, '请求已取消');
      }
      unawaited(
        token.whenCancelled.then((_) {
          if (!dioCancel.isCancelled) {
            dioCancel.cancel();
          }
        }),
      );
    }

    try {
      final response = await _dio.request<String>(
        request.uri.toString(),
        data: request.body,
        cancelToken: dioCancel,
        options: Options(
          method: request.method,
          headers: {
            ...request.headers,
            if (request.contentType != null)
              Headers.contentTypeHeader: request.contentType,
          },
          contentType: request.contentType,
          responseType: ResponseType.plain,
          followRedirects: request.followRedirects,
          validateStatus: (_) => true,
          sendTimeout: request.timeout,
          receiveTimeout: request.timeout,
        ),
      );
      final headers = <String, List<String>>{};
      response.headers.forEach((name, values) {
        headers[name.toLowerCase()] = values;
      });
      return GatewayTransportResponse(
        statusCode: response.statusCode ?? 0,
        headers: headers,
        body: response.data ?? '',
        uri: _finalUri(request.uri, response.redirects),
      );
    } on DioException catch (error) {
      throw _mapDioException(error);
    } catch (error) {
      throw GatewayTransportException(
        TransportFailureKind.unknown,
        '请求失败',
        cause: error,
      );
    }
  }

  @override
  void close() {
    _dio.close(force: true);
  }

  static Uri _finalUri(Uri original, List<RedirectRecord> redirects) {
    var uri = original;
    for (final redirect in redirects) {
      final location = redirect.location;
      uri = location.hasScheme ? location : uri.resolveUri(location);
    }
    return uri;
  }

  static GatewayTransportException _mapDioException(DioException error) {
    switch (error.type) {
      case DioExceptionType.cancel:
        return GatewayTransportException(
          TransportFailureKind.cancelled,
          '请求已取消',
          cause: error,
        );
      case DioExceptionType.connectionTimeout:
      case DioExceptionType.sendTimeout:
      case DioExceptionType.receiveTimeout:
      case DioExceptionType.transformTimeout:
        return GatewayTransportException(
          TransportFailureKind.timeout,
          '请求超时',
          cause: error,
        );
      case DioExceptionType.connectionError:
      case DioExceptionType.badCertificate:
        return GatewayTransportException(
          TransportFailureKind.connection,
          '网络连接失败',
          cause: error,
        );
      case DioExceptionType.badResponse:
        return GatewayTransportException(
          TransportFailureKind.unknown,
          'HTTP ${error.response?.statusCode ?? 0}',
          cause: error,
        );
      case DioExceptionType.unknown:
        final cause = error.error;
        if (cause is SocketException || cause is HttpException || cause is TimeoutException) {
          return GatewayTransportException(
            TransportFailureKind.connection,
            '网络连接失败',
            cause: error,
          );
        }
        return GatewayTransportException(
          TransportFailureKind.unknown,
          '请求失败',
          cause: error,
        );
    }
  }
}
