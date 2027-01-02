enum LogLevel { debug, info, warning, error }

class LogEntry {
  const LogEntry({
    required this.timestamp,
    required this.level,
    required this.tag,
    required this.message,
  });

  final DateTime timestamp;
  final LogLevel level;
  final String tag;
  final String message;

  String format() {
    return '${timestamp.toIso8601String()} [${level.name}] $tag: $message';
  }
}

abstract interface class LogSink {
  void write(LogEntry entry);
}

class InMemoryLogSink implements LogSink {
  InMemoryLogSink({this.maxEntries = 500}) : assert(maxEntries > 0);

  final int maxEntries;
  final List<LogEntry> _entries = [];

  List<LogEntry> get entries => List.unmodifiable(_entries);

  void clear() => _entries.clear();

  @override
  void write(LogEntry entry) {
    _entries.add(entry);
    if (_entries.length > maxEntries) {
      _entries.removeRange(0, _entries.length - maxEntries);
    }
  }
}

final RegExp _sensitiveHeaderPattern = RegExp(
  r'\b(cookie|set-cookie|authorization|proxy-authorization)\s*:\s*[^\r\n]+',
  caseSensitive: false,
);

final RegExp _sensitiveQueryPattern = RegExp(
  r'([?&](?:token|access_token|refresh_token|accesskey|auth|authorization|cookie|password|passwd|pwd|secret|sign|signature|ticket|session|credential|uin|sid)=)([^&#\s]*)',
  caseSensitive: false,
);

final RegExp _sensitiveJsonPattern = RegExp(
  r'("(?:token|access_token|refresh_token|accesskey|auth|authorization|cookie|password|passwd|pwd|secret|sign|signature|ticket|session|credential|uin|sid)"\s*:\s*)(?:"[^"]*"|[^,}\s]+)',
  caseSensitive: false,
);

final RegExp _sensitiveKeyValuePattern = RegExp(
  r'\b(token|access_token|refresh_token|accesskey|password|passwd|pwd|secret|sign|signature|ticket|session|credential|uin|sid)\s*=\s*([^\s&",;]+)',
  caseSensitive: false,
);

final RegExp _authSchemePattern = RegExp(
  r'\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]+',
  caseSensitive: false,
);

final RegExp _urlCredentialsPattern = RegExp(
  r'(https?://)([^/\s:@]+):([^/\s@]+)@',
);

String redactSensitive(String input) {
  var output = input;
  output = output.replaceAllMapped(_sensitiveHeaderPattern, (m) {
    return '${m[1]}: <redacted>';
  });
  output = output.replaceAllMapped(_urlCredentialsPattern, (m) {
    return '${m[1]}<redacted>@';
  });
  output = output.replaceAllMapped(_sensitiveQueryPattern, (m) {
    return '${m[1]}<redacted>';
  });
  output = output.replaceAllMapped(_sensitiveJsonPattern, (m) {
    return '${m[1]}"<redacted>"';
  });
  output = output.replaceAllMapped(_sensitiveKeyValuePattern, (m) {
    return '${m[1]}=<redacted>';
  });
  output = output.replaceAllMapped(_authSchemePattern, (m) {
    return '${m[1]} <redacted>';
  });
  return output;
}

class RedactingLogger {
  RedactingLogger({
    LogSink? sink,
    this.minLevel = LogLevel.debug,
    DateTime Function()? clock,
  }) : sink = sink ?? InMemoryLogSink(),
       _clock = clock ?? DateTime.now;

  final LogSink sink;
  final LogLevel minLevel;
  final DateTime Function() _clock;

  void debug(String tag, String message, {Object? error, StackTrace? stackTrace}) {
    log(LogLevel.debug, tag, message, error: error, stackTrace: stackTrace);
  }

  void info(String tag, String message, {Object? error, StackTrace? stackTrace}) {
    log(LogLevel.info, tag, message, error: error, stackTrace: stackTrace);
  }

  void warning(String tag, String message, {Object? error, StackTrace? stackTrace}) {
    log(LogLevel.warning, tag, message, error: error, stackTrace: stackTrace);
  }

  void error(String tag, String message, {Object? error, StackTrace? stackTrace}) {
    log(LogLevel.error, tag, message, error: error, stackTrace: stackTrace);
  }

  void log(
    LogLevel level,
    String tag,
    String message, {
    Object? error,
    StackTrace? stackTrace,
  }) {
    if (level.index < minLevel.index) {
      return;
    }
    final buffer = StringBuffer(redactSensitive(message));
    if (error != null) {
      buffer.write(' | error=${redactSensitive(error.toString())}');
    }
    if (stackTrace != null) {
      buffer.write(' | stack=${redactSensitive(stackTrace.toString())}');
    }
    sink.write(
      LogEntry(
        timestamp: _clock(),
        level: level,
        tag: tag,
        message: buffer.toString(),
      ),
    );
  }
}
