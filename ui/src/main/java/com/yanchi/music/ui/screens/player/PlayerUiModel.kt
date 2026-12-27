package com.yanchi.music.ui.screens.player

import com.yanchi.music.core.lyrics.LrcParser
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song

/**
 * 播放页的「一份数据」。
 *
 * B7 之前，歌词 / 封面 / 横屏三种版式各自接收 15～22 个参数，字段集合还不一样
 * （封面版多 repeatMode、歌词版多 lyricsLoading/dragging），加一个字段要改三处签名、
 * 三处调用。这里收成一个不可变模型：**版式只决定摆放，不再决定拿哪些数据**。
 */
data class PlayerUiModel(
    val song: Song,
    val index: Int = 0,
    val total: Int = 0,
    /** 实际拿到的档位（可能和用户选的不同） */
    val quality: Quality? = null,
    /** 用户选定的档位；和 [quality] 不同就说明这个源没给出那么高，界面要说清楚 */
    val selectedQuality: Quality? = null,
    val isPlaying: Boolean = false,
    /** 已经在拖进度条时，这里传的是跟随手指的位置，不是播放器真实位置 */
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val lyrics: List<LyricLine> = emptyList(),
    val lyricsLoading: Boolean = false,
    val isFavorite: Boolean = false,
    val repeatMode: Int = 0,
    /** 真正要显示的封面（队列封面优先，已过滤掉非 URL 的假值） */
    val cover: String? = null,
    val dragging: Boolean = false,
    /** 一次性提示，比如「没有无损档，已用标准播放」 */
    val hint: String? = null,
) {
    /** 拖进度条时那一行小字：给某个时间点找对应歌词。没有歌词就是 null */
    fun previewText(ms: Long): String? =
        lyrics.getOrNull(LrcParser.indexAt(lyrics, ms))?.text
}

/**
 * 播放页的「一组动作」。
 *
 * 三种版式共用同一份回调集合；版式之间不复用参数名，避免「改一个回调要顺着三个文件找」。
 */
class PlayerActions(
    val toggle: () -> Unit = {},
    val next: () -> Unit = {},
    val prev: () -> Unit = {},
    val seek: (Float) -> Unit = {},
    /** 拖动中 / 松手的预览位置（null = 松手结束） */
    val preview: (Long?) -> Unit = {},
    val toggleFavorite: () -> Unit = {},
    val collapse: () -> Unit = {},
    val rotate: () -> Unit = {},
    val openQueue: () -> Unit = {},
    val openQuality: () -> Unit = {},
    val cycleRepeat: () -> Unit = {},
    val showCover: () -> Unit = {},
    val showLyrics: () -> Unit = {},
)
