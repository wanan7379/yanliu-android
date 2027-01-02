import 'dart:async';

import '../errors/source_issue.dart';
import '../logging/redacting_logger.dart';
import '../storage/settings_repository.dart';
import 'cookie_jar.dart';
import 'dio_gateway_transport.dart';
import 'gateway_cancel_token.dart';
import 'gateway_clock.dart';
import 'gateway_transport.dart';
import 'gateway_types.dart';
import 'request_pacer.dart';
import 'source_identity.dart';

class RequestGateway {
  RequestGateway({
    GatewayTransport? transport,
    SourceCookieJar? cookieJar,
    this.identityProvider,
    this.logger,
    this.clock = const SystemGatewayClock(),
    AppSettings settings = AppSettings.defaults,
    CooldownPolicy cooldownPolicy = const CooldownPolicy(),
  }) : _transport = transport ?? DioGatewayTransport(),
       _cookies = cookieJar ?? SourceCookieJar(),
       _pacer = RequestPacer(clock: clock, settings: settings, policy: cooldownPolicy);

  final GatewayTransport _transport;
  final SourceCookieJar _cookies;
  final SourceIdentityProvider? identityProvider;
  final RedactingLogger? logger;
  final GatewayClock clock;
  final RequestPacer _pacer;

  SourceCookieJar get cookies => _cookies;

  void configure(AppSettings settings) {
    _pacer.configure(settings);
  }

  void close() {
    _transport.close();
  }

  Future<GatewayResponse> send(GatewayRequest request) async {
    final uri = _resolveUri(request);
    final method = request.method.toUpperCase();
    final maxAttempts = request.isIdempotent ? request.maxRetries + 1 : 1;
    final startedAt = clock.now();
    SourceIssue? lastIssue;

    for (var attempt = 1; attempt <= maxAttempts; attempt++) {
      if (request.cancelToken?.isCancelled ?? false) {
        throw SourceIssue.cancelled(sourceId: request.sourceId);
      }
      _pacer.ensureNotCoolingDown(uri: uri, sourceId: request.sourceId);
      try {
        final response = await _sendOnce(request, uri, method);
        final elapsed = clock.now().difference(startedAt);
        logger?.debug(
          'network',
          '$method ${_redactedUrl(uri)} -> ${response.statusCode} (${elapsed.inMilliseconds}ms)',
        );
        _validateStatus(response, request, uri);
        _pacer.recordSuccess(uri: uri, sourceId: request.sourceId);
        return GatewayResponse(
          statusCode: response.statusCode,
          headers: _normalizeHeaders(response.headers),
          body: response.body,
          uri: response.uri,
          duration: elapsed,
        );
      } on SourceIssue catch (issue) {
        lastIssue = issue;
        if (issue.kind == IssueKind.cancelled || issue.kind == IssueKind.rateLimited) {
          rethrow;
        }
        if (attempt >= maxAttempts || !issue.retryable) {
          rethrow;
        }
        logger?.info(
          'network',
          '$method ${_redactedUrl(uri)} retry $attempt/${maxAttempts - 1}: ${issue.kind.name}',
        );
        await _sleep(request.retryDelay, request.cancelToken, request.sourceId);
      } on GatewayTransportException catch (error) {
        final issue = _mapTransportFailure(error, request.sourceId);
        logger?.warning(
          'network',
          '$method ${_redactedUrl(uri)} failed: ${error.kind.name}',
        );
        if (error.kind == TransportFailureKind.timeout ||
            error.kind == TransportFailureKind.connection) {
          _pacer.recordFailure(
            uri: uri,
            sourceId: request.sourceId,
            rateLimited: false,
          );
        }
        lastIssue = issue;
        if (issue.kind == IssueKind.cancelled) {
          throw issue;
        }
        if (attempt >= maxAttempts || !issue.retryable) {
          throw issue;
        }
        logger?.info(
          'network',
          '$method ${_redactedUrl(uri)} retry $attempt/${maxAttempts - 1}: ${error.kind.name}',
        );
        await _sleep(request.retryDelay, request.cancelToken, request.sourceId);
      }
    }

    throw lastIssue ?? SourceIssue.network('请求失败', sourceId: request.sourceId);
  }

  Future<GatewayTransportResponse> _sendOnce(
    GatewayRequest request,
    Uri uri,
    String method,
  ) async {
    final headers = <String, String>{...request.headers};
    final sourceId = request.sourceId;
    if (sourceId != null) {
      final identity = await identityProvider?.identityFor(sourceId);
      if (identity != null && identity.allowsHost(uri.host)) {
        for (final entry in identity.headers.entries) {
          if (_findHeaderKey(headers, entry.key) == null) {
            headers[entry.key] = entry.value;
          }
        }
      }
      final jarCookie = _cookies.cookieHeaderFor(sourceId, uri);
      if (jarCookie != null) {
        final existingKey = _findHeaderKey(headers, 'cookie');
        if (existingKey != null && headers[existingKey]!.trim().isNotEmpty) {
          headers[existingKey] = '$jarCookie; ${headers[existingKey]}';
        } else {
          headers['Cookie'] = jarCookie;
        }
      }
    }

    await _pacer.acquireHostSlot(uri, cancelToken: request.cancelToken);
    await _pacer.acquirePermit(cancelToken: request.cancelToken);
    try {
      logger?.debug('network', '$method ${_redactedUrl(uri)}');
      final response = await _transport.send(
        GatewayTransportRequest(
          method: method,
          uri: uri,
          headers: headers,
          body: request.body,
          contentType: request.contentType,
          timeout: request.timeout,
          followRedirects: request.followRedirects,
          cancelToken: request.cancelToken,
        ),
      );
      if (sourceId != null) {
        final setCookies = <String>[];
        response.headers.forEach((name, values) {
          if (name.toLowerCase() == 'set-cookie') {
            setCookies.addAll(values);
          }
        });
        if (setCookies.isNotEmpty) {
          _cookies.storeFromResponse(sourceId, response.uri, setCookies);
        }
      }
      return response;
    } finally {
      _pacer.releasePermit();
    }
  }

  void _validateStatus(
    GatewayTransportResponse response,
    GatewayRequest request,
    Uri uri,
  ) {
    final status = response.statusCode;
    if (status >= 200 && status < 300) {
      return;
    }
    final sourceId = request.sourceId;
    if (status == 429 || status == 412) {
      _pacer.recordFailure(uri: uri, sourceId: sourceId, rateLimited: true);
      logger?.warning(
        'network',
        '${request.method.toUpperCase()} ${_redactedUrl(uri)} -> $status (risk-control)',
      );
      throw SourceIssue.rateLimited(
        '请求受限（HTTP $status），请稍后重试',
        sourceId: sourceId,
        statusCode: status,
      );
    }
    if (status == 401 || status == 403) {
      throw SourceIssue.auth(
        status == 401 ? '未登录或登录已失效' : '无权访问或登录已失效',
        sourceId: sourceId,
        statusCode: status,
      );
    }
    if (status == 404) {
      throw SourceIssue(
        kind: IssueKind.notFound,
        message: '资源不存在（HTTP 404）',
        sourceId: sourceId,
        statusCode: status,
        actions: const [IssueAction.switchSource],
      );
    }
    if (status >= 500) {
      _pacer.recordFailure(uri: uri, sourceId: sourceId, rateLimited: false);
      throw SourceIssue(
        kind: IssueKind.network,
        message: '服务端错误（HTTP $status）',
        sourceId: sourceId,
        statusCode: status,
        retryable: true,
        actions: const [IssueAction.retry],
      );
    }
    throw SourceIssue(
      kind: IssueKind.unknown,
      message: '请求失败（HTTP $status）',
      sourceId: sourceId,
      statusCode: status,
    );
  }

  SourceIssue _mapTransportFailure(GatewayTransportException error, String? sourceId) {
    switch (error.kind) {
      case TransportFailureKind.cancelled:
        return SourceIssue.cancelled(sourceId: sourceId);
      case TransportFailureKind.timeout:
        return SourceIssue.network(
          '请求超时',
          sourceId: sourceId,
          retryable: true,
          cause: error,
        );
      case TransportFailureKind.connection:
        return SourceIssue.network(
          '网络连接失败',
          sourceId: sourceId,
          retryable: true,
          cause: error,
        );
      case TransportFailureKind.unknown:
        return SourceIssue.network(
          '请求失败',
          sourceId: sourceId,
          retryable: false,
          cause: error,
        );
    }
  }

  Future<void> _sleep(
    Duration duration,
    GatewayCancelToken? cancelToken,
    String? sourceId,
  ) async {
    if (cancelToken?.isCancelled ?? false) {
      throw SourceIssue.cancelled(sourceId: sourceId);
    }
    if (duration <= Duration.zero) {
      return;
    }
    if (cancelToken == null) {
      await clock.sleep(duration);
      return;
    }
    final cancelled = await Future.any<bool>([
      clock.sleep(duration).then((_) => false),
      cancelToken.whenCancelled.then((_) => true),
    ]);
    if (cancelled) {
      throw SourceIssue.cancelled(sourceId: sourceId);
    }
  }

  static Uri _resolveUri(GatewayRequest request) {
    final base = Uri.parse(request.url);
    if (request.queryParameters.isEmpty) {
      return base;
    }
    return base.replace(
      queryParameters: {...base.queryParameters, ...request.queryParameters},
    );
  }

  static String _redactedUrl(Uri uri) {
    final port = uri.hasPort ? ':${uri.port}' : '';
    return '${uri.scheme}://${uri.host}$port${uri.path}';
  }

  static Map<String, List<String>> _normalizeHeaders(Map<String, List<String>> raw) {
    final result = <String, List<String>>{};
    raw.forEach((name, values) {
      final lower = name.toLowerCase();
      result.update(
        lower,
        (existing) => [...existing, ...values],
        ifAbsent: () => List<String>.of(values),
      );
    });
    return result;
  }

  static String? _findHeaderKey(Map<String, String> headers, String name) {
    final lower = name.toLowerCase();
    for (final key in headers.keys) {
      if (key.toLowerCase() == lower) {
        return key;
      }
    }
    return null;
  }
}
