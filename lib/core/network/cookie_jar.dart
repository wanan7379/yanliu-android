import 'dart:io' show HttpDate;

class StoredCookie {
  const StoredCookie({
    required this.name,
    required this.value,
    required this.domain,
    this.path = '/',
    this.secure = false,
    this.httpOnly = false,
    this.hostOnly = true,
    this.expiresAt,
  });

  final String name;
  final String value;
  final String domain;
  final String path;
  final bool secure;
  final bool httpOnly;
  final bool hostOnly;
  final DateTime? expiresAt;

  bool isExpired(DateTime now) => expiresAt != null && !expiresAt!.isAfter(now);
}

class SourceCookieJar {
  SourceCookieJar({DateTime Function()? clock}) : _clock = clock ?? DateTime.now;

  final DateTime Function() _clock;
  final Map<String, List<StoredCookie>> _bySource = {};

  List<StoredCookie> cookiesFor(String sourceId) {
    final now = _clock();
    final cookies = _bySource[sourceId];
    if (cookies == null) {
      return const [];
    }
    cookies.removeWhere((cookie) => cookie.isExpired(now));
    return List.unmodifiable(cookies);
  }

  String? cookieHeaderFor(String sourceId, Uri uri) {
    final now = _clock();
    final cookies = _bySource[sourceId];
    if (cookies == null || cookies.isEmpty) {
      return null;
    }
    cookies.removeWhere((cookie) => cookie.isExpired(now));
    final matched = cookies.where((cookie) => _matches(cookie, uri)).toList()
      ..sort((a, b) => b.path.length.compareTo(a.path.length));
    if (matched.isEmpty) {
      return null;
    }
    return matched.map((cookie) => '${cookie.name}=${cookie.value}').join('; ');
  }

  void storeFromResponse(String sourceId, Uri uri, Iterable<String> setCookieHeaders) {
    final now = _clock();
    final list = _bySource.putIfAbsent(sourceId, () => <StoredCookie>[]);
    for (final header in setCookieHeaders) {
      final parsed = _parseSetCookie(header, uri, now);
      if (parsed == null) {
        continue;
      }
      final index = list.indexWhere(
        (cookie) =>
            cookie.name == parsed.name &&
            cookie.domain == parsed.domain &&
            cookie.path == parsed.path,
      );
      if (parsed.isExpired(now)) {
        if (index >= 0) {
          list.removeAt(index);
        }
        continue;
      }
      if (index >= 0) {
        list[index] = parsed;
      } else {
        list.add(parsed);
      }
    }
  }

  void putCookies(String sourceId, Iterable<StoredCookie> cookies) {
    final list = _bySource.putIfAbsent(sourceId, () => <StoredCookie>[]);
    for (final cookie in cookies) {
      final index = list.indexWhere(
        (existing) =>
            existing.name == cookie.name &&
            existing.domain == cookie.domain &&
            existing.path == cookie.path,
      );
      if (index >= 0) {
        list[index] = cookie;
      } else {
        list.add(cookie);
      }
    }
  }

  void clear(String sourceId) {
    _bySource.remove(sourceId);
  }

  void clearAll() {
    _bySource.clear();
  }

  bool _matches(StoredCookie cookie, Uri uri) {
    final host = uri.host.toLowerCase();
    if (cookie.secure && uri.scheme != 'https') {
      return false;
    }
    final domainMatched = cookie.hostOnly
        ? host == cookie.domain
        : host == cookie.domain || host.endsWith('.${cookie.domain}');
    if (!domainMatched) {
      return false;
    }
    final path = uri.path.isEmpty ? '/' : uri.path;
    return _pathMatches(path, cookie.path);
  }

  static bool _pathMatches(String requestPath, String cookiePath) {
    if (cookiePath == '/' || requestPath == cookiePath) {
      return true;
    }
    if (!requestPath.startsWith(cookiePath)) {
      return false;
    }
    if (cookiePath.endsWith('/')) {
      return true;
    }
    return requestPath.length > cookiePath.length && requestPath[cookiePath.length] == '/';
  }

  static bool _domainMatchesHost(String domain, String host) {
    return host == domain || host.endsWith('.$domain');
  }

  StoredCookie? _parseSetCookie(String raw, Uri uri, DateTime now) {
    final parts = raw.split(';');
    final pair = parts.first.trim();
    final eq = pair.indexOf('=');
    if (eq <= 0) {
      return null;
    }
    final name = pair.substring(0, eq).trim();
    final value = pair.substring(eq + 1).trim();
    if (name.isEmpty) {
      return null;
    }

    var domain = uri.host.toLowerCase();
    var hostOnly = true;
    var path = _defaultPath(uri.path);
    var secure = false;
    var httpOnly = false;
    DateTime? expiresAt;
    int? maxAge;

    for (final attribute in parts.skip(1)) {
      final trimmed = attribute.trim();
      if (trimmed.isEmpty) {
        continue;
      }
      final index = trimmed.indexOf('=');
      final key = (index >= 0 ? trimmed.substring(0, index) : trimmed).trim().toLowerCase();
      final attrValue = index >= 0 ? trimmed.substring(index + 1).trim() : '';
      if (key == 'domain') {
        final normalized = attrValue.toLowerCase().replaceFirst(RegExp(r'^\.'), '');
        if (normalized.isEmpty || !_domainMatchesHost(normalized, uri.host.toLowerCase())) {
          return null;
        }
        domain = normalized;
        hostOnly = false;
      } else if (key == 'path') {
        if (attrValue.startsWith('/')) {
          path = attrValue;
        }
      } else if (key == 'secure') {
        secure = true;
      } else if (key == 'httponly') {
        httpOnly = true;
      } else if (key == 'max-age') {
        final parsed = int.tryParse(attrValue);
        if (parsed != null) {
          maxAge = parsed;
        }
      } else if (key == 'expires') {
        try {
          expiresAt = HttpDate.parse(attrValue);
        } catch (_) {
          // Ignore malformed expires attributes.
        }
      }
    }

    if (maxAge != null) {
      expiresAt = maxAge <= 0
          ? now.subtract(const Duration(seconds: 1))
          : now.add(Duration(seconds: maxAge));
    }

    return StoredCookie(
      name: name,
      value: value,
      domain: domain,
      path: path,
      secure: secure,
      httpOnly: httpOnly,
      hostOnly: hostOnly,
      expiresAt: expiresAt,
    );
  }

  static String _defaultPath(String requestPath) {
    if (requestPath.isEmpty || !requestPath.startsWith('/')) {
      return '/';
    }
    final lastSlash = requestPath.lastIndexOf('/');
    if (lastSlash <= 0) {
      return '/';
    }
    return requestPath.substring(0, lastSlash);
  }
}
