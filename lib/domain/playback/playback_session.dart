import '../../core/errors/source_issue.dart';
import '../entities/quality.dart';
import 'playback_queue.dart';

enum PlaybackStatus { idle, loading, playing, paused, buffering, ended, error }

/// 播放会话快照：状态机每次变更都产出新的不可变实例。
/// 不承载全应用总状态，只描述播放领域自身。
class PlaybackSession {
  const PlaybackSession({
    this.status = PlaybackStatus.idle,
    this.queue = const PlaybackQueue(),
    this.positionMs = 0,
    this.durationMs = 0,
    this.bufferedMs = 0,
    this.speed = 1.0,
    this.volume = 1.0,
    this.quality,
    this.route = '',
    this.sleepTimerAt,
    this.error,
  });

  final PlaybackStatus status;
  final PlaybackQueue queue;
  final int positionMs;
  final int durationMs;
  final int bufferedMs;
  final double speed;
  final double volume;
  final Quality? quality;
  final String route;
  final DateTime? sleepTimerAt;
  final SourceIssue? error;

  PlaybackQueueItem? get current => queue.current;

  bool get isPlaying => status == PlaybackStatus.playing;
  bool get isBuffering => status == PlaybackStatus.buffering;
  bool get hasError => status == PlaybackStatus.error && error != null;

  PlaybackSession copyWith({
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
    return PlaybackSession(
      status: status ?? this.status,
      queue: queue ?? this.queue,
      positionMs: positionMs ?? this.positionMs,
      durationMs: durationMs ?? this.durationMs,
      bufferedMs: bufferedMs ?? this.bufferedMs,
      speed: speed ?? this.speed,
      volume: volume ?? this.volume,
      quality: clearQuality ? null : (quality ?? this.quality),
      route: route ?? this.route,
      sleepTimerAt:
          clearSleepTimer ? null : (sleepTimerAt ?? this.sleepTimerAt),
      error: clearError ? null : (error ?? this.error),
    );
  }

  @override
  String toString() {
    return 'PlaybackSession(${status.name}, current=$current, '
        'position=$positionMs/$durationMs, speed=$speed, error=$error)';
  }
}
