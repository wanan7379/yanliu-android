enum IssueKind {
  network,
  rateLimited,
  auth,
  copyright,
  parse,
  unsupported,
  notFound,
  cancelled,
  unknown,
}

enum IssueAction { retry, login, switchSource, openSettings }

class AppException implements Exception {
  const AppException({required this.message, this.cause});

  final String message;
  final Object? cause;

  @override
  String toString() => '$runtimeType: $message';
}

class SourceIssue extends AppException {
  const SourceIssue({
    required super.message,
    required this.kind,
    this.sourceId,
    this.statusCode,
    this.retryable = false,
    this.actions = const [],
    super.cause,
  });

  factory SourceIssue.network(
    String message, {
    String? sourceId,
    bool retryable = true,
    Object? cause,
  }) {
    return SourceIssue(
      kind: IssueKind.network,
      message: message,
      sourceId: sourceId,
      retryable: retryable,
      actions: retryable ? const [IssueAction.retry] : const [],
      cause: cause,
    );
  }

  factory SourceIssue.rateLimited(
    String message, {
    String? sourceId,
    int? statusCode,
    Object? cause,
  }) {
    return SourceIssue(
      kind: IssueKind.rateLimited,
      message: message,
      sourceId: sourceId,
      statusCode: statusCode,
      retryable: false,
      actions: const [IssueAction.switchSource],
      cause: cause,
    );
  }

  factory SourceIssue.auth(
    String message, {
    String? sourceId,
    int? statusCode,
    Object? cause,
  }) {
    return SourceIssue(
      kind: IssueKind.auth,
      message: message,
      sourceId: sourceId,
      statusCode: statusCode,
      actions: const [IssueAction.login],
      cause: cause,
    );
  }

  factory SourceIssue.parse(
    String message, {
    String? sourceId,
    Object? cause,
  }) {
    return SourceIssue(
      kind: IssueKind.parse,
      message: message,
      sourceId: sourceId,
      actions: const [IssueAction.switchSource],
      cause: cause,
    );
  }

  factory SourceIssue.unsupported(
    String message, {
    String? sourceId,
    Object? cause,
  }) {
    return SourceIssue(
      kind: IssueKind.unsupported,
      message: message,
      sourceId: sourceId,
      cause: cause,
    );
  }

  factory SourceIssue.cancelled({String? sourceId}) {
    return SourceIssue(
      kind: IssueKind.cancelled,
      message: '请求已取消',
      sourceId: sourceId,
    );
  }

  final IssueKind kind;
  final String? sourceId;
  final int? statusCode;
  final bool retryable;
  final List<IssueAction> actions;

  @override
  String toString() {
    final buffer = StringBuffer('SourceIssue(${kind.name}');
    if (sourceId != null) {
      buffer.write(', source=$sourceId');
    }
    if (statusCode != null) {
      buffer.write(', status=$statusCode');
    }
    buffer.write('): $message');
    return buffer.toString();
  }
}

enum NoticeSeverity { info, warning, error }

class Notice {
  const Notice({
    required this.message,
    this.title,
    this.severity = NoticeSeverity.info,
    this.issue,
  });

  final String? title;
  final String message;
  final NoticeSeverity severity;
  final SourceIssue? issue;
}
