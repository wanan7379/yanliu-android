import 'dart:async';
import 'dart:math';

import '../../core/errors/source_issue.dart';
import '../entities/quality.dart';
import 'media_request.dart';
import 'playback_queue.dart';
import 'playback_session.dart';

/// 播放领域状态机：纯 Dart，只通过 [PlaybackBackend] 与平台交互。
/// UI 发送意图（play / pause / seek / next ...），状态通过 [stream] 广播。
class PlaybackController {
  PlaybackController({
    required this.backend,
    PlaybackSession? initial,
  }) {
    if (initial != null) {
      _state = initial;
    }
    _subscription = backend.events.listen(
      _onBackendEvent,
      onError: _onBackendStreamError,
    );
    _emit();
  }

  final PlaybackBackend backend;
  StreamSubscription<PlaybackBackendEvent>? _subscription;
  final StreamController<PlaybackSession> _stateController =
      StreamController<PlaybackSession>.broadcast();

  PlaybackSession _state = const PlaybackSession();
  int _generation = 0;
  bool _disposed = false;

  static const double minSpeed = 0.5;
  static const double maxSpeed = 3.0;
  static const int previousRestartThresholdMs = 3000;

  PlaybackSession get state => _state;
  Stream<PlaybackSession> get stream => _stateController.stream;
  BackendCapabilities get capabilities => backend.capabilities;

  Future<void> play() async {
    if (_disposed) {
      return;
    }
    final snapshot = _state;
    if (snapshot.status == PlaybackStatus.playing ||
        snapshot.status == PlaybackStatus.loading) {
      return;
    }
    final current = snapshot.current;
    if (current == null) {
      if (snapshot.queue.isNotEmpty) {
        await _loadAt(0);
      }
      return;
    }
    if (snapshot.status == PlaybackStatus.idle ||
        snapshot.status == PlaybackStatus.ended ||
        snapshot.status == PlaybackStatus.error) {
      await _loadAt(snapshot.queue.currentIndex);
      return;
    }
    final restarted = await _guardBackend(
      backend.play,
      sourceId: current.sourceId,
    );
    if (restarted && !_disposed) {
      _patch(status: PlaybackStatus.playing, clearError: true);
    }
  }

  Future<void> pause() async {
    if (_disposed) {
      return;
    }
    if (_state.status != PlaybackStatus.playing &&
        _state.status != PlaybackStatus.buffering) {
      return;
    }
    final ok = await _guardBackend(
      backend.pause,
      sourceId: _state.current?.sourceId,
    );
    if (ok && !_disposed) {
      _patch(status: PlaybackStatus.paused, clearError: true);
    }
  }

  Future<void> seek(int positionMs) async {
    if (_disposed) {
      return;
    }
    final snapshot = _state;
    final current = snapshot.current;
    if (current == null ||
        snapshot.status == PlaybackStatus.idle ||
        snapshot.status == PlaybackStatus.error) {
      return;
    }
    final target = _clampPosition(positionMs, snapshot.durationMs);
    final ok = await _guardBackend(
      () => backend.seek(target),
      sourceId: current.sourceId,
    );
    if (ok && !_disposed) {
      _patch(positionMs: target, clearError: true);
    }
  }

  Future<void> next() async {
    if (_disposed) {
      return;
    }
    final target = _state.queue.nextIndex();
    if (target == null) {
      _patch(status: PlaybackStatus.ended, positionMs: _state.durationMs);
      return;
    }
    await _loadAt(target);
  }

  Future<void> previous() async {
    if (_disposed) {
      return;
    }
    final snapshot = _state;
    if (snapshot.positionMs > previousRestartThresholdMs) {
      await seek(0);
      return;
    }
    final target = snapshot.queue.previousIndex();
    if (target == null) {
      await seek(0);
      return;
    }
    await _loadAt(target);
  }

  Future<void> playAt(int index) async {
    if (_disposed || index < 0 || index >= _state.queue.length) {
      return;
    }
    await _loadAt(index);
  }

  void setMode(PlaybackMode mode, {Random? random}) {
    if (_disposed) {
      return;
    }
    _patch(queue: _state.queue.withMode(mode, random: random));
  }

  Future<void> addToQueue(
    PlaybackQueueItem item, {
    bool playNow = false,
  }) async {
    if (_disposed) {
      return;
    }
    final nextQueue = _state.queue.add(item);
    _patch(queue: nextQueue);
    if (playNow) {
      await _loadAt(nextQueue.length - 1);
    }
  }

  Future<void> removeAt(int index) async {
    if (_disposed || index < 0 || index >= _state.queue.length) {
      return;
    }
    final wasCurrent = index == _state.queue.currentIndex;
    final nextQueue = _state.queue.removeAt(index);
    if (!wasCurrent) {
      _patch(queue: nextQueue);
      return;
    }
    if (nextQueue.isEmpty) {
      _generation++;
      _patch(
        queue: nextQueue,
        status: PlaybackStatus.idle,
        positionMs: 0,
        durationMs: 0,
        bufferedMs: 0,
        clearError: true,
      );
      return;
    }
    _patch(queue: nextQueue);
    await _loadAt(nextQueue.currentIndex);
  }

  void moveInQueue(int from, int to) {
    if (_disposed) {
      return;
    }
    final next = _state.queue.move(from, to);
    if (!identical(next, _state.queue)) {
      _patch(queue: next);
    }
  }

  Future<void> clearQueue() async {
    if (_disposed) {
      return;
    }
    _generation++;
    _patch(
      queue: _state.queue.clear(),
      status: PlaybackStatus.idle,
      positionMs: 0,
      durationMs: 0,
      bufferedMs: 0,
      clearError: true,
    );
  }

  Future<void> setSpeed(double speed) async {
    if (_disposed) {
      return;
    }
    final target = speed.clamp(minSpeed, maxSpeed);
    final ok = await _guardBackend(
      () => backend.setSpeed(target),
      sourceId: _state.current?.sourceId,
    );
    if (ok && !_disposed) {
      _patch(speed: target, clearError: true);
    }
  }

  Future<void> setVolume(double volume) async {
    if (_disposed) {
      return;
    }
    final target = volume.clamp(0.0, 1.0);
    final ok = await _guardBackend(
      () => backend.setVolume(target),
      sourceId: _state.current?.sourceId,
    );
    if (ok && !_disposed) {
      _patch(volume: target, clearError: true);
    }
  }

  /// 音质 / 线路偏好落在会话状态中；实际重新解析媒体 URL 由 PlaybackHub 负责。
  void setQuality(Quality quality) {
    if (!_disposed) {
      _patch(quality: quality);
    }
  }

  void setRoute(String route) {
    if (!_disposed) {
      _patch(route: route);
    }
  }

  void setSleepTimer(Duration? duration, {DateTime? now}) {
    if (_disposed) {
      return;
    }
    if (duration == null || duration <= Duration.zero) {
      _patch(clearSleepTimer: true);
      return;
    }
    _patch(sleepTimerAt: (now ?? DateTime.now()).add(duration));
  }

  /// 供外部时钟或服务定时调用；到点后暂停播放并清除定时器。
  Future<bool> checkSleepTimer({DateTime? now}) async {
    if (_disposed) {
      return false;
    }
    final deadline = _state.sleepTimerAt;
    if (deadline == null) {
      return false;
    }
    final current = now ?? DateTime.now();
    if (current.isBefore(deadline)) {
      return false;
    }
    _patch(clearSleepTimer: true);
    await pause();
    return true;
  }

  Future<void> dispose() async {
    if (_disposed) {
      return;
    }
    _disposed = true;
    _generation++;
    await _subscription?.cancel();
    _subscription = null;
    await backend.dispose();
    await _stateController.close();
  }

  Future<void> _loadAt(int index) async {
    if (_disposed || index < 0 || index >= _state.queue.items.length) {
      return;
    }
    final item = _state.queue.items[index];
    final request = item.request;
    final generation = ++_generation;
    _patch(
      status: PlaybackStatus.loading,
      queue: _state.queue.copyWith(currentIndex: index),
      positionMs: 0,
      bufferedMs: 0,
      durationMs: item.durationMs,
      clearError: true,
    );
    if (request == null || request.url.isEmpty) {
      if (generation == _generation && !_disposed) {
        _patch(
          status: PlaybackStatus.error,
          error: SourceIssue.parse(
            '队列项缺少可播放的媒体地址',
            sourceId: item.sourceId,
          ),
        );
      }
      return;
    }
    try {
      await backend.load(request);
      await backend.setSpeed(_state.speed);
      await backend.setVolume(_state.volume);
      if (generation != _generation || _disposed) {
        return;
      }
      await backend.play();
    } catch (error) {
      if (generation == _generation && !_disposed) {
        _patch(
          status: PlaybackStatus.error,
          error: _asIssue(error, sourceId: item.sourceId),
        );
      }
      return;
    }
    if (generation == _generation && !_disposed) {
      _patch(status: PlaybackStatus.playing, clearError: true);
    }
  }

  Future<void> _handleEnded() async {
    if (_disposed) {
      return;
    }
    final snapshot = _state;
    if (snapshot.queue.mode == PlaybackMode.loopOne) {
      final index = snapshot.queue.currentIndex;
      if (index >= 0) {
        await _loadAt(index);
      }
      return;
    }
    final next = snapshot.queue.nextIndex(autoAdvance: true);
    if (next == null || next == snapshot.queue.currentIndex) {
      _patch(status: PlaybackStatus.ended, positionMs: snapshot.durationMs);
      return;
    }
    await _loadAt(next);
  }

  Future<bool> _guardBackend(
    Future<void> Function() action, {
    String? sourceId,
  }) async {
    try {
      await action();
      return true;
    } catch (error) {
      if (!_disposed) {
        _patch(
          status: PlaybackStatus.error,
          error: _asIssue(error, sourceId: sourceId),
        );
      }
      return false;
    }
  }

  void _onBackendEvent(PlaybackBackendEvent event) {
    if (_disposed || _state.queue.isEmpty) {
      return;
    }
    switch (event) {
      case BackendPositionChanged(:final positionMs):
        _patch(positionMs: positionMs < 0 ? 0 : positionMs);
      case BackendBufferedChanged(:final bufferedMs):
        _patch(bufferedMs: bufferedMs < 0 ? 0 : bufferedMs);
      case BackendDurationChanged(:final durationMs):
        _patch(durationMs: durationMs < 0 ? 0 : durationMs);
      case BackendPlaying():
        if (_state.status == PlaybackStatus.loading ||
            _state.status == PlaybackStatus.buffering ||
            _state.status == PlaybackStatus.paused) {
          _patch(status: PlaybackStatus.playing, clearError: true);
        }
      case BackendPaused():
        if (_state.status == PlaybackStatus.playing ||
            _state.status == PlaybackStatus.buffering) {
          _patch(status: PlaybackStatus.paused);
        }
      case BackendBuffering():
        if (_state.status == PlaybackStatus.playing ||
            _state.status == PlaybackStatus.loading) {
          _patch(status: PlaybackStatus.buffering);
        }
      case BackendEnded():
        unawaited(_handleEnded());
      case BackendFailed(:final issue):
        _patch(status: PlaybackStatus.error, error: issue);
    }
  }

  void _onBackendStreamError(Object error, StackTrace stackTrace) {
    if (!_disposed) {
      _patch(
        status: PlaybackStatus.error,
        error: _asIssue(error, sourceId: _state.current?.sourceId),
      );
    }
  }

  void _patch({
    PlaybackStatus? status,
    PlaybackQueue? queue,
    int? positionMs,
    int? durationMs,
    int? bufferedMs,
    double? speed,
    double? volume,
    Quality? quality,
    bool clearQuality = false,
    String? route,
    DateTime? sleepTimerAt,
    bool clearSleepTimer = false,
    SourceIssue? error,
    bool clearError = false,
  }) {
    _state = _state.copyWith(
      status: status,
      queue: queue,
      positionMs: positionMs,
      durationMs: durationMs,
      bufferedMs: bufferedMs,
      speed: speed,
      volume: volume,
      quality: quality,
      clearQuality: clearQuality,
      route: route,
      sleepTimerAt: sleepTimerAt,
      clearSleepTimer: clearSleepTimer,
      error: error,
      clearError: clearError,
    );
    _emit();
  }

  void _emit() {
    if (!_disposed) {
      _stateController.add(_state);
    }
  }

  int _clampPosition(int positionMs, int durationMs) {
    if (positionMs < 0) {
      return 0;
    }
    return durationMs > 0 ? min(positionMs, durationMs) : positionMs;
  }

  SourceIssue _asIssue(Object error, {String? sourceId}) {
    if (error is SourceIssue) {
      return error;
    }
    return SourceIssue.network(
      '播放后端发生异常：$error',
      sourceId: sourceId,
      cause: error,
    );
  }
}
