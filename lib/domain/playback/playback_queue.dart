import 'dart:math';

import 'media_request.dart';

/// 队列项：内容引用 + 来源 + 可选已解析的播放请求。
/// 真正的取流解析由 PlaybackHub 负责，领域层不感知具体站点。
class PlaybackQueueItem {
  const PlaybackQueueItem({
    required this.id,
    required this.sourceId,
    required this.title,
    this.artist = '',
    this.cover = '',
    this.durationMs = 0,
    this.request,
    this.extra = const {},
  });

  final String id;
  final String sourceId;
  final String title;
  final String artist;
  final String cover;
  final int durationMs;
  final MediaRequest? request;
  final Map<String, String> extra;

  bool get hasRequest => request != null && request!.url.isNotEmpty;

  @override
  bool operator ==(Object other) {
    return identical(this, other) ||
        other is PlaybackQueueItem &&
            other.id == id &&
            other.sourceId == sourceId &&
            other.title == title &&
            other.artist == artist &&
            other.cover == cover &&
            other.durationMs == durationMs &&
            other.request == request &&
            other.extra.toString() == extra.toString();
  }

  @override
  int get hashCode =>
      Object.hash(id, sourceId, title, artist, cover, durationMs, request);

  @override
  String toString() => 'PlaybackQueueItem($sourceId:$id, title=$title)';
}

enum PlaybackMode {
  /// 顺序播放，到队尾停止。
  sequential,

  /// 列表循环。
  loopAll,

  /// 单曲循环（自动播完时重播当前项；手动切歌仍前进）。
  loopOne,

  /// 随机播放：按 [PlaybackQueue.shuffleOrder] 遍历一轮后从头循环。
  shuffle,
}

/// 不可变播放队列。所有变更方法返回新实例，避免 UI 与领域层共享可变状态。
class PlaybackQueue {
  const PlaybackQueue({
    this.items = const [],
    this.currentIndex = -1,
    this.mode = PlaybackMode.sequential,
    this.shuffleOrder = const [],
  });

  final List<PlaybackQueueItem> items;
  final int currentIndex;
  final PlaybackMode mode;
  final List<int> shuffleOrder;

  bool get isEmpty => items.isEmpty;
  bool get isNotEmpty => items.isNotEmpty;
  int get length => items.length;

  PlaybackQueueItem? get current =>
      currentIndex >= 0 && currentIndex < items.length ? items[currentIndex] : null;

  bool get hasCurrent => current != null;

  PlaybackQueue copyWith({
    List<PlaybackQueueItem>? items,
    int? currentIndex,
    PlaybackMode? mode,
    List<int>? shuffleOrder,
  }) {
    return PlaybackQueue(
      items: items ?? this.items,
      currentIndex: currentIndex ?? this.currentIndex,
      mode: mode ?? this.mode,
      shuffleOrder: shuffleOrder ?? this.shuffleOrder,
    );
  }

  PlaybackQueue add(PlaybackQueueItem item) {
    final nextItems = [...items, item];
    final nextOrder = mode == PlaybackMode.shuffle
        ? [...shuffleOrder, items.length]
        : shuffleOrder;
    final nextIndex = currentIndex < 0 ? 0 : currentIndex;
    return PlaybackQueue(
      items: nextItems,
      currentIndex: nextIndex,
      mode: mode,
      shuffleOrder: nextOrder,
    );
  }

  PlaybackQueue addAll(Iterable<PlaybackQueueItem> incoming) {
    var next = this;
    for (final item in incoming) {
      next = next.add(item);
    }
    return next;
  }

  PlaybackQueue insert(int index, PlaybackQueueItem item) {
    final safe = index.clamp(0, items.length);
    final nextItems = [...items];
    nextItems.insert(safe, item);
    final nextOrder = _remapOrder(
      shuffleOrder,
      insertedAt: safe,
    );
    final nextCurrent = currentIndex >= safe ? currentIndex + 1 : currentIndex;
    return PlaybackQueue(
      items: nextItems,
      currentIndex: nextItems.isEmpty ? -1 : (currentIndex < 0 ? 0 : nextCurrent),
      mode: mode,
      shuffleOrder: nextOrder,
    );
  }

  PlaybackQueue removeAt(int index) {
    if (index < 0 || index >= items.length) {
      return this;
    }
    final nextItems = [...items]..removeAt(index);
    var nextCurrent = currentIndex;
    if (nextItems.isEmpty) {
      nextCurrent = -1;
    } else if (index < currentIndex) {
      nextCurrent = currentIndex - 1;
    } else if (index == currentIndex && nextCurrent >= nextItems.length) {
      nextCurrent = nextItems.length - 1;
    }
    final nextOrder = shuffleOrder
        .where((itemIndex) => itemIndex != index)
        .map((itemIndex) => itemIndex > index ? itemIndex - 1 : itemIndex)
        .toList();
    return PlaybackQueue(
      items: nextItems,
      currentIndex: nextCurrent,
      mode: mode,
      shuffleOrder: nextOrder,
    );
  }

  PlaybackQueue move(int from, int to) {
    if (from < 0 ||
        from >= items.length ||
        to < 0 ||
        to >= items.length ||
        from == to) {
      return this;
    }
    final nextItems = [...items];
    final moved = nextItems.removeAt(from);
    nextItems.insert(to, moved);
    var nextCurrent = currentIndex;
    if (currentIndex == from) {
      nextCurrent = to;
    } else if (from < currentIndex && to >= currentIndex) {
      nextCurrent = currentIndex - 1;
    } else if (from > currentIndex && to <= currentIndex) {
      nextCurrent = currentIndex + 1;
    }
    final nextOrder = <int>[];
    for (final itemIndex in shuffleOrder) {
      var mapped = itemIndex;
      if (itemIndex == from) {
        mapped = to;
      } else if (from < itemIndex && to >= itemIndex) {
        mapped = itemIndex - 1;
      } else if (from > itemIndex && to <= itemIndex) {
        mapped = itemIndex + 1;
      }
      nextOrder.add(mapped);
    }
    return PlaybackQueue(
      items: nextItems,
      currentIndex: nextCurrent,
      mode: mode,
      shuffleOrder: nextOrder,
    );
  }

  PlaybackQueue clear() => PlaybackQueue(mode: mode);

  /// 切换播放模式；切到 shuffle 时以当前项为队首生成一条确定性的乱序路径。
  PlaybackQueue withMode(PlaybackMode newMode, {Random? random}) {
    if (newMode != PlaybackMode.shuffle) {
      return copyWith(mode: newMode, shuffleOrder: const []);
    }
    final order = <int>[];
    if (currentIndex >= 0 && currentIndex < items.length) {
      order.add(currentIndex);
    }
    final rest = <int>[
      for (var i = 0; i < items.length; i++)
        if (!order.contains(i)) i,
    ];
    final rng = random ?? Random();
    for (var i = rest.length - 1; i > 0; i--) {
      final j = rng.nextInt(i + 1);
      final tmp = rest[i];
      rest[i] = rest[j];
      rest[j] = tmp;
    }
    order.addAll(rest);
    return copyWith(mode: newMode, shuffleOrder: order);
  }

  /// 下一项索引。
  /// [autoAdvance] 为 true 表示自动播完推进，单曲循环会返回当前项；
  /// 手动点「下一首」时为 false，单曲循环照常前进。
  int? nextIndex({bool autoAdvance = false}) {
    if (items.isEmpty) {
      return null;
    }
    if (currentIndex < 0) {
      return mode == PlaybackMode.shuffle && shuffleOrder.isNotEmpty
          ? shuffleOrder.first
          : 0;
    }
    if (autoAdvance && mode == PlaybackMode.loopOne) {
      return currentIndex;
    }
    if (mode == PlaybackMode.shuffle) {
      final order = shuffleOrder.isNotEmpty
          ? shuffleOrder
          : [for (var i = 0; i < items.length; i++) i];
      final position = order.indexOf(currentIndex);
      final nextPosition = position + 1;
      return nextPosition < order.length ? order[nextPosition] : order.first;
    }
    final next = currentIndex + 1;
    if (next < items.length) {
      return next;
    }
    return mode == PlaybackMode.loopAll ? 0 : null;
  }

  int? previousIndex() {
    if (items.isEmpty) {
      return null;
    }
    if (currentIndex < 0) {
      return 0;
    }
    if (mode == PlaybackMode.shuffle) {
      final order = shuffleOrder.isNotEmpty
          ? shuffleOrder
          : [for (var i = 0; i < items.length; i++) i];
      final position = order.indexOf(currentIndex);
      final prev = position - 1;
      return prev >= 0 ? order[prev] : order.last;
    }
    final prev = currentIndex - 1;
    if (prev >= 0) {
      return prev;
    }
    return mode == PlaybackMode.loopAll ? items.length - 1 : null;
  }

  List<int> _remapOrder(List<int> order, {required int insertedAt}) {
    if (mode != PlaybackMode.shuffle) {
      return const [];
    }
    final mapped = <int>[
      for (final itemIndex in order)
        itemIndex >= insertedAt ? itemIndex + 1 : itemIndex,
      insertedAt,
    ];
    return mapped;
  }
}
