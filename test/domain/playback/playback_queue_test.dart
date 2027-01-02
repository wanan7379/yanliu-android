import 'dart:math';

import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/domain/playback/playback_queue.dart';

PlaybackQueueItem _item(String id) => PlaybackQueueItem(
      id: id,
      sourceId: 'test',
      title: 'title-$id',
    );

void main() {
  test('starts empty and selects first item on add', () {
    const empty = PlaybackQueue();
    expect(empty.isEmpty, true);
    expect(empty.current, isNull);
    expect(empty.nextIndex(), isNull);
    expect(empty.previousIndex(), isNull);

    final one = empty.add(_item('a'));
    expect(one.currentIndex, 0);
    expect(one.current?.id, 'a');
    expect(one.length, 1);
  });

  test('sequential and loopAll navigation', () {
    final queue = PlaybackQueue(items: [
      _item('a'),
      _item('b'),
      _item('c'),
    ], currentIndex: 2);

    expect(queue.nextIndex(), isNull);
    expect(queue.previousIndex(), 1);
    expect(queue.copyWith(mode: PlaybackMode.loopAll).nextIndex(), 0);
    expect(
      queue.copyWith(currentIndex: 0, mode: PlaybackMode.loopAll).previousIndex(),
      2,
    );
    expect(
      queue.copyWith(mode: PlaybackMode.loopOne).nextIndex(autoAdvance: true),
      2,
    );
    expect(
      queue.copyWith(mode: PlaybackMode.loopOne).nextIndex(),
      isNull,
    );
  });

  test('shuffle uses deterministic permutation with current first', () {
    final base = PlaybackQueue(
      items: [_item('a'), _item('b'), _item('c'), _item('d')],
      currentIndex: 1,
    );
    final shuffled = base.withMode(PlaybackMode.shuffle, random: Random(7));
    expect(shuffled.shuffleOrder.first, 1);
    expect(shuffled.shuffleOrder.toSet(), {0, 1, 2, 3});
    expect(shuffled.nextIndex(), shuffled.shuffleOrder[1]);
    expect(
      shuffled.copyWith(currentIndex: shuffled.shuffleOrder.last).nextIndex(),
      1,
    );
    expect(
      shuffled.copyWith(currentIndex: 1).previousIndex(),
      shuffled.shuffleOrder.last,
    );
    expect(base.withMode(PlaybackMode.sequential).shuffleOrder, isEmpty);
  });

  test('removeAt keeps current index coherent', () {
    final queue = PlaybackQueue(
      items: [_item('a'), _item('b'), _item('c')],
      currentIndex: 2,
      mode: PlaybackMode.shuffle,
      shuffleOrder: const [2, 0, 1],
    );

    final removedBefore = queue.removeAt(0);
    expect(removedBefore.currentIndex, 1);
    expect(removedBefore.current?.id, 'c');
    expect(removedBefore.shuffleOrder, [1, 0]);

    final removedCurrent = queue.removeAt(2);
    expect(removedCurrent.currentIndex, 1);
    expect(removedCurrent.current?.id, 'b');
    expect(removedCurrent.shuffleOrder, [0, 1]);

    final cleared = removedCurrent.removeAt(1).removeAt(0);
    expect(cleared.isEmpty, true);
    expect(cleared.currentIndex, -1);
    expect(cleared.shuffleOrder, isEmpty);
  });

  test('insert and move update indices and shuffle order', () {
    final queue = PlaybackQueue(
      items: [_item('a'), _item('b'), _item('c')],
      currentIndex: 1,
      mode: PlaybackMode.shuffle,
      shuffleOrder: const [1, 0, 2],
    );

    final inserted = queue.insert(0, _item('x'));
    expect(inserted.currentIndex, 2);
    expect(inserted.current?.id, 'b');
    expect(inserted.shuffleOrder, [2, 1, 3, 0]);

    final moved = queue.move(0, 2);
    expect(moved.items.map((item) => item.id).toList(), ['b', 'c', 'a']);
    expect(moved.currentIndex, 0);
    expect(moved.current?.id, 'b');
    expect(moved.shuffleOrder, [0, 2, 1]);
  });
}
