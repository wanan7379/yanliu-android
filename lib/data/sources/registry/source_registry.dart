import 'dart:convert';

import '../../../core/errors/source_issue.dart';
import '../engine/source_config.dart';
import '../engine/source_config_parser.dart';

Map<String, dynamic>? _asMap(Object? value) {
  if (value is Map<String, dynamic>) {
    return value;
  }
  if (value is Map<Object?, Object?>) {
    return <String, dynamic>{
      for (final entry in value.entries) '${entry.key}': entry.value,
    };
  }
  return null;
}

enum SourceHealthStatus { unknown, healthy, degraded, cooling }

class SourceHealth {
  const SourceHealth({
    this.status = SourceHealthStatus.unknown,
    this.failures = 0,
    this.lastIssue,
    this.cooldownUntil,
  });

  final SourceHealthStatus status;
  final int failures;
  final SourceIssue? lastIssue;
  final DateTime? cooldownUntil;

  bool inCooldown(DateTime now) =>
      cooldownUntil != null && now.isBefore(cooldownUntil!);

  SourceHealth copyWith({
    SourceHealthStatus? status,
    int? failures,
    Object? lastIssue = _unset,
    Object? cooldownUntil = _unset,
  }) {
    return SourceHealth(
      status: status ?? this.status,
      failures: failures ?? this.failures,
      lastIssue: identical(lastIssue, _unset)
          ? this.lastIssue
          : lastIssue == null
              ? null
              : lastIssue as SourceIssue,
      cooldownUntil: identical(cooldownUntil, _unset)
          ? this.cooldownUntil
          : cooldownUntil == null
              ? null
              : cooldownUntil as DateTime,
    );
  }

  static const Object _unset = Object();
}

class SourceEntry {
  const SourceEntry({
    required this.config,
    required this.document,
    this.enabled = true,
    this.priority = 100,
    this.health = const SourceHealth(),
  });

  factory SourceEntry.fromDocument(
    Object? raw, {
    bool enabled = true,
    int priority = 100,
  }) {
    final document = _asMap(raw);
    if (document == null) {
      throw SourceIssue.parse('源配置必须是 JSON 对象');
    }
    return SourceEntry(
      config: SourceConfigParser.parse(document),
      document: document,
      enabled: enabled,
      priority: priority,
    );
  }

  final SourceConfig config;
  final Map<String, dynamic> document;
  final bool enabled;
  final int priority;
  final SourceHealth health;

  String get id => config.id;

  SourceEntry copyWith({
    SourceConfig? config,
    Map<String, dynamic>? document,
    bool? enabled,
    int? priority,
    SourceHealth? health,
  }) {
    return SourceEntry(
      config: config ?? this.config,
      document: document ?? this.document,
      enabled: enabled ?? this.enabled,
      priority: priority ?? this.priority,
      health: health ?? this.health,
    );
  }
}

/// 源配置注册表：内置配置 + 用户导入、启用/优先级与健康度管理。
/// 纯 Dart，不依赖 Flutter 资源系统或具体站点；由上层注入原始 JSON。
class SourceRegistry {
  SourceRegistry({Iterable<SourceEntry> entries = const []}) {
    for (final entry in entries) {
      _entries[entry.id] = entry;
    }
  }

  final Map<String, SourceEntry> _entries = {};

  static const int defaultPriority = 100;
  static const int degradeThreshold = 3;
  static const Duration failureCooldown = Duration(seconds: 15);
  static const Duration riskCooldown = Duration(seconds: 60);

  int get length => _entries.length;
  bool get isEmpty => _entries.isEmpty;

  SourceEntry? get(String id) => _entries[id];

  /// 按优先级升序（小者优先）、id 字典序排列。
  List<SourceEntry> get entries {
    final list = _entries.values.toList();
    list.sort((a, b) {
      final byPriority = a.priority.compareTo(b.priority);
      return byPriority != 0 ? byPriority : a.id.compareTo(b.id);
    });
    return list;
  }

  /// 列出支持 [kind] 的源；默认只返回启用且不在冷却期的源。
  List<SourceEntry> sourcesFor(
    String kind, {
    bool includeDisabled = false,
    bool includeCooling = false,
    DateTime? now,
  }) {
    final normalized = kind.trim().toUpperCase();
    final moment = now ?? DateTime.now();
    return entries
        .where((entry) =>
            entry.config.kinds.contains(normalized) &&
            (includeDisabled || entry.enabled) &&
            (includeCooling || !entry.health.inCooldown(moment)))
        .toList();
  }

  /// 指定内容类型的主力源。
  SourceEntry? primary(String kind, {DateTime? now}) {
    final list = sourcesFor(kind, now: now);
    return list.isEmpty ? null : list.first;
  }

  /// 主力源失败后的下一个候选源。
  SourceEntry? nextFallback(
    String kind,
    String failedId, {
    DateTime? now,
  }) {
    for (final entry in sourcesFor(kind, now: now)) {
      if (entry.id != failedId) {
        return entry;
      }
    }
    return null;
  }

  /// 导入单份配置（对象或数组），全部解析通过后才写入，避免半成功。
  List<SourceEntry> importJson(String jsonText) {
    Object? decoded;
    try {
      decoded = jsonDecode(jsonText);
    } catch (error) {
      throw SourceIssue.parse('源配置 JSON 解析失败：$error', cause: error);
    }
    final documents = decoded is List<Object?>
        ? decoded
        : decoded is Map<String, dynamic>
            ? [decoded]
            : null;
    if (documents == null) {
      throw SourceIssue.parse('源配置必须是 JSON 对象或对象数组');
    }
    return importDocuments(documents);
  }

  List<SourceEntry> importDocuments(List<Object?> documents) {
    final parsed = <SourceEntry>[
      for (final document in documents)
        SourceEntry.fromDocument(document),
    ];
    final result = <SourceEntry>[];
    for (final incoming in parsed) {
      final existing = _entries[incoming.id];
      final next = existing == null
          ? incoming
          : incoming.copyWith(
              enabled: existing.enabled,
              priority: existing.priority,
              health: existing.health,
            );
      _entries[next.id] = next;
      result.add(next);
    }
    return result;
  }

  String exportJson({bool pretty = true}) {
    final documents = entries.map((entry) => entry.document).toList();
    return pretty
        ? const JsonEncoder.withIndent('  ').convert(documents)
        : jsonEncode(documents);
  }

  bool remove(String id) => _entries.remove(id) != null;

  SourceEntry? setEnabled(String id, bool enabled) {
    final existing = _entries[id];
    if (existing == null) {
      return null;
    }
    final next = existing.copyWith(enabled: enabled);
    _entries[id] = next;
    return next;
  }

  SourceEntry? setPriority(String id, int priority) {
    final existing = _entries[id];
    if (existing == null) {
      return null;
    }
    final next = existing.copyWith(priority: priority);
    _entries[id] = next;
    return next;
  }

  SourceEntry? recordSuccess(String id) {
    final existing = _entries[id];
    if (existing == null) {
      return null;
    }
    final next = existing.copyWith(
      health: const SourceHealth(status: SourceHealthStatus.healthy),
    );
    _entries[id] = next;
    return next;
  }

  SourceEntry? recordFailure(
    String id,
    SourceIssue issue, {
    DateTime? now,
  }) {
    final existing = _entries[id];
    if (existing == null) {
      return null;
    }
    final failures = existing.health.failures + 1;
    final cooldown = issue.kind == IssueKind.rateLimited ||
            issue.kind == IssueKind.auth
        ? riskCooldown
        : failures >= degradeThreshold
            ? failureCooldown
            : null;
    final moment = now ?? DateTime.now();
    final status = cooldown != null
        ? SourceHealthStatus.cooling
        : failures >= degradeThreshold
            ? SourceHealthStatus.degraded
            : SourceHealthStatus.healthy;
    final next = existing.copyWith(
      health: existing.health.copyWith(
        status: status,
        failures: failures,
        lastIssue: issue,
        cooldownUntil: cooldown == null ? null : moment.add(cooldown),
      ),
    );
    _entries[id] = next;
    return next;
  }

}
