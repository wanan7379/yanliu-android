import '../../core/errors/source_issue.dart';
import '../entities/quality.dart';

enum MediaKind { audio, video, live }

/// 播放后端收到的媒体请求：仅包含地址、请求头与播放参数，
/// 不携带站点协议或 UI 状态。
class MediaRequest {
  const MediaRequest({
    required this.url,
    this.kind = MediaKind.audio,
    this.headers = const {},
    this.quality,
    this.format = 'mp3',
    this.sourceId,
    this.title = '',
    this.artist = '',
    this.cover = '',
    this.extra = const {},
  });

  final String url;
  final MediaKind kind;
  final Map<String, String> headers;
  final Quality? quality;
  final String format;
  final String? sourceId;
  final String title;
  final String artist;
  final String cover;
  final Map<String, String> extra;

  MediaRequest copyWith({
    String? url,
    MediaKind? kind,
    Map<String, String>? headers,
    Object? quality = _unset,
    String? format,
    Object? sourceId = _unset,
    String? title,
    String? artist,
    String? cover,
    Map<String, String>? extra,
  }) {
    return MediaRequest(
      url: url ?? this.url,
      kind: kind ?? this.kind,
      headers: headers ?? this.headers,
      quality: identical(quality, _unset)
          ? this.quality
          : quality == null
              ? null
              : quality as Quality,
      format: format ?? this.format,
      sourceId: identical(sourceId, _unset)
          ? this.sourceId
          : sourceId == null
              ? null
              : sourceId as String,
      title: title ?? this.title,
      artist: artist ?? this.artist,
      cover: cover ?? this.cover,
      extra: extra ?? this.extra,
    );
  }

  static const Object _unset = Object();

  @override
  String toString() =>
      'MediaRequest(${kind.name}, $sourceId, ${quality?.wireName ?? format}, $title)';
}

/// 平台后端能力位：UI 与领域层据此隐藏或降级入口。
class BackendCapabilities {
  const BackendCapabilities({
    this.pip = false,
    this.surface = false,
    this.audioSession = false,
  });

  final bool pip;
  final bool surface;
  final bool audioSession;

  @override
  bool operator ==(Object other) {
    return identical(this, other) ||
        other is BackendCapabilities &&
            other.pip == pip &&
            other.surface == surface &&
            other.audioSession == audioSession;
  }

  @override
  int get hashCode => Object.hash(pip, surface, audioSession);
}

sealed class PlaybackBackendEvent {
  const PlaybackBackendEvent();
}

final class BackendPositionChanged extends PlaybackBackendEvent {
  const BackendPositionChanged(this.positionMs);

  final int positionMs;
}

final class BackendBufferedChanged extends PlaybackBackendEvent {
  const BackendBufferedChanged(this.bufferedMs);

  final int bufferedMs;
}

final class BackendDurationChanged extends PlaybackBackendEvent {
  const BackendDurationChanged(this.durationMs);

  final int durationMs;
}

final class BackendPlaying extends PlaybackBackendEvent {
  const BackendPlaying();
}

final class BackendPaused extends PlaybackBackendEvent {
  const BackendPaused();
}

final class BackendBuffering extends PlaybackBackendEvent {
  const BackendBuffering();
}

final class BackendEnded extends PlaybackBackendEvent {
  const BackendEnded();
}

final class BackendFailed extends PlaybackBackendEvent {
  const BackendFailed(this.issue);

  final SourceIssue issue;
}

/// 播放器后端抽象：领域状态机只依赖此接口，不直接依赖 just_audio /
/// video_player 或任何平台插件。
abstract interface class PlaybackBackend {
  Stream<PlaybackBackendEvent> get events;

  BackendCapabilities get capabilities;

  Future<void> load(MediaRequest request);

  Future<void> play();

  Future<void> pause();

  Future<void> seek(int positionMs);

  Future<void> setSpeed(double speed);

  Future<void> setVolume(double volume);

  Future<void> dispose();
}
