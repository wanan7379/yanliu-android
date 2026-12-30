package com.yanchi.music.ui.video

import androidx.media3.common.Player
import com.yanchi.music.core.log.YLog
import com.yanchi.music.player.PlaybackHub
import com.yanchi.music.player.VideoEngine

/**
 * 视频流「该不该出声」的唯一裁决口。
 *
 * 全工程只有一个播放器实例（`VideoEngine`），视频流、全屏 MV 页、音乐页共用它。
 * 只靠 `PlaybackHub.isPlaying()` 判活不够：卡在 buffering 时它是 false，页面走了播放器会自己起来。
 *
 * 判定：
 * - 卡片（owner=FEED）**且** 有内容 **且**（在放 或 在缓冲）才算「活的」，才需要停；
 * - 只有「是我们停的」才在回来时自动续（用户自己按的暂停不碰）；
 * - 入口共用：`VideoScreen` 的 dispose / active 变化，`AppScaffold` 的 tab 变化。
 *   同一实例的归属（owner）由 `VideoEngine` 保证，这里只管可见性，不抢 source。
 */
object FeedGate {

    @Volatile
    var pausedByLeave: Boolean = false
        private set

    /** 当前是不是「视频流在放（含正在缓冲）」——判断要不要停 */
    private fun feedAlive(): Boolean {
        if (VideoEngine.ownerOf() != VideoEngine.OWNER_FEED) return false
        if (PlaybackHub.mediaItemCount() <= 0) return false
        return PlaybackHub.isPlaying() || PlaybackHub.playbackState() == Player.STATE_BUFFERING
    }

    /** 视频流离开可见区（切 tab、被全屏页/覆盖层盖住、退出这一页）：停掉，并记下是我们停的 */
    fun leave(why: String) {
        if (!feedAlive()) return
        PlaybackHub.pause()
        pausedByLeave = true
        YLog.i("video", "视频流离开可见区 -> 暂停（$why）")
    }

    /** 回到可见区：只有上次是我们停的才续播 */
    fun back(why: String) {
        if (!pausedByLeave) return
        pausedByLeave = false
        if (VideoEngine.ownerOf() != VideoEngine.OWNER_FEED) return
        if (PlaybackHub.mediaItemCount() <= 0) return
        PlaybackHub.play()
        YLog.i("video", "回到视频流 -> 接着放（$why）")
    }

    /** 用户自己按了暂停/播放：标记作废，别在回来时误续 */
    fun userTouched() {
        pausedByLeave = false
    }
}
