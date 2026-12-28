package com.yanchi.music.ui.live

import android.app.Activity
import android.app.PictureInPictureParams
import android.util.Rational
import com.yanchi.music.core.log.YLog

/**
 * 直播画中画入口。
 *
 * LiveRoomScreen 只在**有原生画面**时 [setReady]（网页兜底 / 语音房不进小窗），
 * MainActivity 在 `onUserLeaveHint()`（按 Home 离开）里调 [enter]。
 * 进来的是当前这个 Activity，所以小窗里继续是直播间的视频画面。
 */
object LivePip {
    @Volatile
    private var ready: Boolean = false

    fun setReady(on: Boolean) {
        ready = on
    }

    /** 按 Home 时调用：进入成功返回 true；不支持/没画面不抛，交给系统按普通退后台处理 */
    fun enter(activity: Activity): Boolean {
        if (!ready || activity.isFinishing || activity.isDestroyed || activity.isInPictureInPictureMode) {
            return false
        }
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()
        return runCatching { activity.enterPictureInPictureMode(params) }
            .onFailure { e ->
                YLog.w("live", "进入画中画失败：${e.javaClass.simpleName} ${e.message}")
            }
            .getOrDefault(false)
    }
}
