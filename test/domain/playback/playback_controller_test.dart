import 'dart:async';
import 'dart:math';

import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';
import 'package:yanting/domain/entities/quality.dart';
import 'package:yanting/domain/playback/media_request.dart';
import 'package:yanting/domain/playback/playback_controller.dart';
import 'package:yanting/domain/playback/playback_queue.dart';
import 'package:yanting/domain/playback/playback_session.dart';

class FakePlaybackBackend implements PlaybackBackend {
  final _events = StreamController<PlaybackBackendEvent>.broadcast();

  @override
  Stream<PlaybackBackendEvent> get events => _events.stream;

  @override
  BackendCapabilities get capabilities =>
      const BackendCapabilities(pip: true, audioSession: true);

  final List<String> calls = [];
  String? loadedUrl;
  double speed = 1.0;
  double volume = 1.0;
  String? failMethod;
  Object? failure;
  bool disposed = false;

  Future<void> emit(PlaybackBackendEvent event) async {
    _events.add(event);
    await Future<void>.delayed(Duration.zero);
  }

  void fail(String method, Object error) {
    failMethod = method;
    failure = error;
  }

  void clearFailure() {
    failMethod = null;
    failure = null;
  }

  void _check(String method) {
    calls.add(method);
    if (failMethod == method && failure != null) {
      throw failure!;
    }
  }

  @override
  Future<void> load(MediaRequest request) async {
    _check('load');
    loadedUrl = request.url;
  }

  @override
  Future<void> play() async => _check('play');

  @override
  Future<void> pause() async => _check('pause');

  @override
  Future<void> seek(int positionMs) async => _check('seek');

  @override
  Future<void> setSpeed(double value) async {
    _check('setSpeed');
    speed = value;
  }

  @override
  Future<void> setVolume(double value) async {
    _check('setVolume');
    volume = value;
  }

  @override
  Future<void> dispose() async {
    calls.add('dispose');
    disposed = true;
    await _events.close();
  }
}

PlaybackQueueItem _item(
  String id, {
  String url = '',
  int durationMs = 60000,
}) {
  return PlaybackQueueItem(
    id: id,
    sourceId: 'demo',
    title: 'Song $id',
    durationMs: durationMs,
    request: MediaRequest(
      url: url.isEmpty ? 'https://example.test/$id.mp3' : url,
      sourceId: 'demo',
      title: 'Song $id',
    ),
  );
}

PlaybackController _controllerWith(
  List<PlaybackQueueItem> items, {
  PlaybackMode mode = PlaybackMode.sequential,
  FakePlaybackBackend? backend,
}) {
  final fake = backend ?? FakePlaybackBackend();
  final controller = PlaybackController(
    backend: fake,
    initial: PlaybackSession(
      queue: PlaybackQueue(
        items: items,
        currentIndex: items.isEmpty ? -1 : 0,
        mode: mode,
      ),
    ),
  );
  return controller;
}

void main() {
  test('play, pause and seek drive the backend and clamp positions', () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith([_item('a')], backend: backend);
    final emissions = <PlaybackStatus>[];
    controller.stream.listen((session) => emissions.add(session.status));

    await controller.play();
    expect(controller.state.status, PlaybackStatus.playing);
    expect(backend.loadedUrl, 'https://example.test/a.mp3');
    expect(backend.calls, containsAll(['load', 'setSpeed', 'setVolume', 'play']));

    await backend.emit(const BackendDurationChanged(180000));
    await backend.emit(const BackendBufferedChanged(45000));
    await backend.emit(const BackendPositionChanged(12000));
    expect(controller.state.durationMs, 180000);
    expect(controller.state.bufferedMs, 45000);
    expect(controller.state.positionMs, 12000);

    await controller.seek(-100);
    expect(controller.state.positionMs, 0);
    await controller.seek(999999);
    expect(controller.state.positionMs, 180000);
    expect(backend.calls.where((call) => call == 'seek').length, 2);

    await controller.pause();
    expect(controller.state.status, PlaybackStatus.paused);
    await controller.play();
    expect(controller.state.status, PlaybackStatus.playing);
    expect(emissions, contains(PlaybackStatus.paused));
    await controller.dispose();
  });

  test('next, previous and restart-on-previous behave by mode', () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith(
      [_item('a'), _item('b'), _item('c')],
      backend: backend,
    );
    await controller.play();
    expect(controller.state.current?.id, 'a');

    await controller.next();
    expect(controller.state.current?.id, 'b');

    await controller.seek(10000);
    await controller.previous();
    expect(controller.state.current?.id, 'b');
    expect(controller.state.positionMs, 0);

    await controller.previous();
    expect(controller.state.current?.id, 'a');

    controller.setMode(PlaybackMode.loopAll);
    await controller.previous();
    expect(controller.state.current?.id, 'c');
    await controller.next();
    expect(controller.state.current?.id, 'a');
    await controller.dispose();
  });

  test('backend ended auto-advances, loops one, or stops at the end', () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith(
      [_item('a'), _item('b')],
      backend: backend,
    );
    await controller.play();
    await backend.emit(const BackendEnded());
    await Future<void>.delayed(Duration.zero);
    expect(controller.state.current?.id, 'b');

    controller.setMode(PlaybackMode.loopOne);
    await backend.emit(const BackendEnded());
    await Future<void>.delayed(Duration.zero);
    expect(controller.state.current?.id, 'b');
    expect(backend.loadedUrl, 'https://example.test/b.mp3');

    await backend.emit(const BackendEnded());
    await Future<void>.delayed(Duration.zero);
    expect(controller.state.status, PlaybackStatus.playing);

    controller.setMode(PlaybackMode.sequential);
    await backend.emit(const BackendEnded());
    await Future<void>.delayed(Duration.zero);
    expect(controller.state.status, PlaybackStatus.ended);
    expect(controller.state.positionMs, 60000);
    await controller.dispose();
  });

  test('shuffle mode cycles through the generated order', () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith(
      [_item('a'), _item('b'), _item('c')],
      backend: backend,
    );
    controller.setMode(PlaybackMode.shuffle, random: Random(1));
    final order = controller.state.queue.shuffleOrder;
    expect(order.first, 0);

    for (final index in order.skip(1)) {
      await controller.next();
      expect(controller.state.queue.currentIndex, index);
    }
    await controller.next();
    expect(controller.state.queue.currentIndex, order.first);
    await controller.dispose();
  });

  test('queue add, remove, move and clear keep state coherent', () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith([_item('a')], backend: backend);
    await controller.play();

    await controller.addToQueue(_item('b'));
    expect(controller.state.current?.id, 'a');
    expect(controller.state.queue.length, 2);

    await controller.removeAt(0);
    expect(controller.state.current?.id, 'b');
    expect(backend.loadedUrl, 'https://example.test/b.mp3');

    await controller.addToQueue(_item('c'), playNow: true);
    expect(controller.state.current?.id, 'c');
    expect(controller.state.status, PlaybackStatus.playing);

    controller.moveInQueue(0, 1);
    expect(
      controller.state.queue.items.map((item) => item.id).toList(),
      ['c', 'b'],
    );

    await controller.removeAt(0);
    expect(controller.state.current?.id, 'b');

    await controller.clearQueue();
    expect(controller.state.queue.isEmpty, true);
    expect(controller.state.status, PlaybackStatus.idle);
    expect(controller.state.positionMs, 0);
    await controller.dispose();
  });

  test('speed, volume, quality, route and sleep timer are normalized', () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith([_item('a')], backend: backend);
    await controller.play();

    await controller.setSpeed(9.0);
    expect(controller.state.speed, PlaybackController.maxSpeed);
    expect(backend.speed, PlaybackController.maxSpeed);
    await controller.setSpeed(0.1);
    expect(controller.state.speed, PlaybackController.minSpeed);

    await controller.setVolume(2.0);
    expect(controller.state.volume, 1.0);
    await controller.setVolume(-0.5);
    expect(controller.state.volume, 0.0);

    controller.setQuality(Quality.lossless);
    controller.setRoute('line-2');
    expect(controller.state.quality, Quality.lossless);
    expect(controller.state.route, 'line-2');

    final now = DateTime.utc(2027, 1, 2, 12);
    controller.setSleepTimer(const Duration(minutes: 5), now: now);
    expect(await controller.checkSleepTimer(now: now), false);
    expect(await controller.checkSleepTimer(now: now.add(const Duration(minutes: 6))), true);
    expect(controller.state.sleepTimerAt, isNull);
    expect(controller.state.status, PlaybackStatus.paused);
    await controller.dispose();
  });

  test('backend events update status and stream errors map to SourceIssue',
      () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith([_item('a')], backend: backend);
    await controller.play();

    await backend.emit(const BackendBuffering());
    expect(controller.state.status, PlaybackStatus.buffering);
    await backend.emit(const BackendPlaying());
    expect(controller.state.status, PlaybackStatus.playing);
    await backend.emit(const BackendPaused());
    expect(controller.state.status, PlaybackStatus.paused);

    final issue = SourceIssue.rateLimited('too many requests', sourceId: 'demo');
    await backend.emit(BackendFailed(issue));
    expect(controller.state.status, PlaybackStatus.error);
    expect(controller.state.error, issue);
    expect(controller.state.hasError, true);

    await controller.play();
    expect(controller.state.status, PlaybackStatus.playing);
    expect(controller.state.error, isNull);

    await backend.emit(const BackendPositionChanged(-5));
    expect(controller.state.positionMs, 0);
    await controller.dispose();
  });

  test('missing media request, load failure and play failure produce errors',
      () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith([
      const PlaybackQueueItem(id: 'raw', sourceId: 'demo', title: 'Unresolved'),
    ], backend: backend);

    await controller.play();
    expect(controller.state.status, PlaybackStatus.error);
    expect(controller.state.error?.kind, IssueKind.parse);
    await controller.dispose();

    final resolvedBackend = FakePlaybackBackend();
    final resolvedController = _controllerWith(
      [_item('a')],
      backend: resolvedBackend,
    );
    resolvedBackend.fail('load', SourceIssue.auth('login required', sourceId: 'demo'));
    await resolvedController.play();
    expect(resolvedController.state.status, PlaybackStatus.error);
    expect(resolvedController.state.error?.kind, IssueKind.auth);
    expect(
      resolvedController.state.error?.actions,
      contains(IssueAction.login),
    );

    resolvedBackend.clearFailure();
    resolvedBackend.fail('play', StateError('backend broken'));
    await resolvedController.play();
    expect(resolvedController.state.status, PlaybackStatus.error);
    expect(resolvedController.state.error?.kind, IssueKind.network);
    expect(
      resolvedController.state.error?.message,
      contains('backend broken'),
    );

    resolvedBackend.clearFailure();
    await resolvedController.play();
    expect(resolvedController.state.status, PlaybackStatus.playing);
    await resolvedController.dispose();
  });

  test('pause, seek, setSpeed and setVolume failures are surfaced', () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith([_item('a')], backend: backend);
    await controller.play();

    backend.fail('seek', Exception('seek denied'));
    await controller.seek(1000);
    expect(controller.state.error?.kind, IssueKind.network);
    expect(controller.state.positionMs, 0);

    backend.fail('pause', Exception('pause denied'));
    await controller.pause();
    expect(controller.state.status, PlaybackStatus.error);

    backend.fail('setSpeed', Exception('speed denied'));
    await controller.setSpeed(1.5);
    expect(controller.state.speed, 1.0);
    expect(controller.state.error?.message, contains('speed denied'));

    backend.fail('setVolume', Exception('volume denied'));
    await controller.setVolume(0.5);
    expect(controller.state.volume, 1.0);
    expect(controller.state.error?.message, contains('volume denied'));

    await controller.dispose();
  });

  test('dispose cancels backend and is idempotent', () async {
    final backend = FakePlaybackBackend();
    final controller = _controllerWith([_item('a')], backend: backend);
    await controller.play();

    await controller.dispose();
    await controller.dispose();
    expect(backend.disposed, true);
    expect(backend.calls.where((call) => call == 'dispose').length, 1);
    await controller.play();
    expect(backend.calls.where((call) => call == 'load').length, 1);
  });
}
