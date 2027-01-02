import 'dart:async';

import '../errors/source_issue.dart';
import '../storage/settings_repository.dart';
import 'gateway_cancel_token.dart';
import 'gateway_clock.dart';

class CooldownPolicy {
  const CooldownPolicy({
    this.networkFailureThreshold = 3,
    this.networkBaseCooldown = const Duration(seconds: 10),
    this.rateLimitBaseCooldown = const Duration(seconds: 30),
    this.maxCooldown = const Duration(minutes: 5),
  });

  final int networkFailureThreshold;
  final Duration networkBaseCooldown;
  final Duration rateLimitBaseCooldown;
  final Duration maxCooldown;
}

class RequestPacer {
  RequestPacer({
    AppSettings settings = AppSettings.defaults,
    this.clock = const SystemGatewayClock(),
    this.policy = const CooldownPolicy(),
  }) : _settings = settings.normalized();

  static const List<String> _bilibiliSuffixes = [
    'bilibili.com',
    'bilibili.cn',
    'bilibili.net',
    'bilibili.tv',
    'bilivideo.com',
    'bilivideo.cn',
    'biliapi.com',
    'biliapi.net',
    'hdslb.com',
    'b23.tv',
    'acg.tv',
  ];

  final GatewayClock clock;
  final CooldownPolicy policy;

  AppSettings _settings;
  int _inFlight = 0;
  final List<_PermitWaiter> _waiters = [];
  final Map<String, DateTime> _nextHostSlot = {};
  final Map<String, _CooldownState> _cooldowns = {};

  AppSettings get settings => _settings;

  int get inFlight => _inFlight;

  void configure(AppSettings settings) {
    _settings = settings.normalized();
    _pumpWaiters();
  }

  bool isBilibiliHost(String host) {
    final normalized = host.toLowerCase();
    for (final suffix in _bilibiliSuffixes) {
      if (normalized == suffix || normalized.endsWith('.$suffix')) {
        return true;
      }
    }
    return false;
  }

  Future<void> acquireHostSlot(Uri uri, {GatewayCancelToken? cancelToken}) async {
    final host = uri.host.toLowerCase();
    final interval = Duration(milliseconds: _intervalMsForHost(host));
    final now = clock.now();
    final reserved = _nextHostSlot[host];
    final slot = (reserved != null && reserved.isAfter(now)) ? reserved : now;
    _nextHostSlot[host] = slot.add(interval);
    _pruneHostSlots(now);
    await _sleep(slot.difference(now), cancelToken);
  }

  Future<void> acquirePermit({GatewayCancelToken? cancelToken}) async {
    if (cancelToken?.isCancelled ?? false) {
      throw SourceIssue.cancelled();
    }
    if (_inFlight < _settings.concurrency) {
      _inFlight++;
      return;
    }
    final waiter = _PermitWaiter();
    _waiters.add(waiter);
    if (cancelToken != null) {
      unawaited(
        cancelToken.whenCancelled.then((_) {
          if (waiter.completer.isCompleted) {
            return;
          }
          if (_waiters.remove(waiter)) {
            waiter.completer.completeError(SourceIssue.cancelled());
          }
        }),
      );
    }
    await waiter.completer.future;
    if (cancelToken?.isCancelled ?? false) {
      releasePermit();
      throw SourceIssue.cancelled();
    }
  }

  void releasePermit() {
    if (_inFlight <= 0) {
      return;
    }
    _inFlight--;
    _pumpWaiters();
  }

  void ensureNotCoolingDown({required Uri uri, String? sourceId}) {
    final now = clock.now();
    SourceIssue? issue;
    for (final key in _cooldownKeys(uri, sourceId)) {
      final state = _cooldowns[key];
      if (state == null || state.until == null) {
        continue;
      }
      if (!state.until!.isAfter(now)) {
        continue;
      }
      final seconds = (state.until!.difference(now).inMilliseconds / 1000).ceil();
      issue ??= state.rateLimited
          ? SourceIssue.rateLimited('请求过于频繁，请 ${seconds}s 后重试', sourceId: sourceId)
          : SourceIssue.network(
              '连续请求失败，请 ${seconds}s 后重试',
              sourceId: sourceId,
              retryable: false,
            );
    }
    if (issue != null) {
      throw issue;
    }
  }

  void recordSuccess({required Uri uri, String? sourceId}) {
    final now = clock.now();
    for (final key in _cooldownKeys(uri, sourceId)) {
      final state = _cooldowns[key];
      if (state == null) {
        continue;
      }
      if (state.until != null && state.until!.isAfter(now)) {
        continue;
      }
      _cooldowns.remove(key);
    }
  }

  void recordFailure({
    required Uri uri,
    String? sourceId,
    required bool rateLimited,
  }) {
    final now = clock.now();
    for (final key in _cooldownKeys(uri, sourceId)) {
      final current = _cooldowns[key];
      final failures = (current?.failures ?? 0) + 1;
      var until = current?.until;
      var kindRateLimited = current?.rateLimited ?? false;
      if (rateLimited) {
        final exponent = (failures - 1).clamp(0, 5);
        var cooldown = policy.rateLimitBaseCooldown * (1 << exponent);
        if (cooldown > policy.maxCooldown) {
          cooldown = policy.maxCooldown;
        }
        until = now.add(cooldown);
        kindRateLimited = true;
      } else if (failures >= policy.networkFailureThreshold) {
        final exponent = (failures - policy.networkFailureThreshold).clamp(0, 5);
        var cooldown = policy.networkBaseCooldown * (1 << exponent);
        if (cooldown > policy.maxCooldown) {
          cooldown = policy.maxCooldown;
        }
        final candidate = now.add(cooldown);
        if (until == null || candidate.isAfter(until)) {
          until = candidate;
          kindRateLimited = false;
        }
      }
      _cooldowns[key] = _CooldownState(
        failures: failures,
        until: until,
        rateLimited: kindRateLimited,
      );
    }
  }

  List<String> _cooldownKeys(Uri uri, String? sourceId) {
    final host = uri.host.toLowerCase();
    final family = isBilibiliHost(host) ? 'bilibili' : host;
    return [
      if (sourceId != null && sourceId.isNotEmpty) 'source:$sourceId',
      'site:$family',
    ];
  }

  int _intervalMsForHost(String host) {
    return isBilibiliHost(host)
        ? _settings.bilibiliIntervalMs
        : _settings.sameHostIntervalMs;
  }

  void _pruneHostSlots(DateTime now) {
    if (_nextHostSlot.length <= 64) {
      return;
    }
    final cutoff = now.subtract(const Duration(minutes: 5));
    _nextHostSlot.removeWhere((_, slot) => slot.isBefore(cutoff));
  }

  Future<void> _sleep(Duration duration, GatewayCancelToken? cancelToken) async {
    if (cancelToken?.isCancelled ?? false) {
      throw SourceIssue.cancelled();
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
      throw SourceIssue.cancelled();
    }
  }

  void _pumpWaiters() {
    while (_inFlight < _settings.concurrency && _waiters.isNotEmpty) {
      final waiter = _waiters.removeAt(0);
      if (waiter.completer.isCompleted) {
        continue;
      }
      _inFlight++;
      waiter.completer.complete();
    }
  }
}

class _PermitWaiter {
  final Completer<void> completer = Completer<void>();
}

class _CooldownState {
  const _CooldownState({
    required this.failures,
    required this.until,
    required this.rateLimited,
  });

  final int failures;
  final DateTime? until;
  final bool rateLimited;
}
