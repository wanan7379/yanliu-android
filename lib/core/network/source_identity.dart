class SourceIdentity {
  const SourceIdentity({
    required this.sourceId,
    this.headers = const {},
    this.allowedHosts = const [],
  });

  final String sourceId;
  final Map<String, String> headers;
  final List<String> allowedHosts;

  bool allowsHost(String host) {
    final normalized = host.toLowerCase();
    for (final pattern in allowedHosts) {
      final candidate = pattern.toLowerCase();
      if (candidate.startsWith('.')) {
        final bare = candidate.substring(1);
        if (normalized == bare || normalized.endsWith(candidate)) {
          return true;
        }
      } else if (normalized == candidate) {
        return true;
      }
    }
    return false;
  }
}

abstract interface class SourceIdentityProvider {
  Future<SourceIdentity?> identityFor(String sourceId);
}
