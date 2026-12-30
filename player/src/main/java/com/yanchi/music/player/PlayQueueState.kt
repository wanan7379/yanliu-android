package com.yanchi.music.player

import com.yanchi.music.data.model.Song

/**
 * 播放队列的跨层快照：ViewModel 写，PlaybackService 里的播放器包装读。
 * 供 MediaSession 得知「队列多长、现在第几首」，通知卡才有「下一首」，
 * 点击后走我们自己的换歌逻辑。
 */
object PlayQueueState {
    @Volatile
    var songs: List<Song> = emptyList()

    @Volatile
    var index: Int = -1

    @Volatile
    var onNext: (() -> Unit)? = null

    @Volatile
    var onPrev: (() -> Unit)? = null

    fun update(songs: List<Song>, index: Int, next: () -> Unit, prev: () -> Unit) {
        this.songs = songs
        this.index = index
        this.onNext = next
        this.onPrev = prev
    }

    fun reset() {
        songs = emptyList()
        index = -1
        onNext = null
        onPrev = null
    }
}
