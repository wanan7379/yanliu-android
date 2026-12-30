package com.yanchi.music.ui.pip

import android.app.Activity
import android.app.PictureInPictureParams
import android.util.Rational
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.local.PipPrefs

/**
 * 系统画中画（PiP）的总入口。直播和全屏播放页共用这一份，谁有画面谁就 [setReady]。
 *
 * **视频流页（`VideoScreen` 那一栏）明确不进小窗**（2026-12-30 念澄定的）：那一页整页都是
 * 上下滑的卡片和控件，缩进小窗既看不清也没法操作，按 Home 就只走普通后台播放。
 * 所以 `Kind.Video` 现在只有 MV / 全屏播放页会报。
 *
 * 三件事：
 *  1. **有没有画面**：直播间只有原生画面才算（网页兜底 / 语音房进了小窗是黑的）；
 *     全屏播放页 player 建好了才算。
 *  2. **自动进**：`MainActivity.onUserLeaveHint()`（按 Home / 切应用）→ [enterAuto]，
 *     按设置页的开关决定，直播与视频各一条（[PipPrefs]）。
 *  3. **页内那颗按钮**不是「立刻进小窗」，而是这条开关的**状态**：点它只翻 [PipPrefs]，
 *     关着时置灰（表示按 Home 不会缩成小窗，画面留在后台出声、播放实例不销毁）。
 *     2026-12-30 念澄定的口径：按钮反映状态，别让人以为点了就一定能缩小窗。
 *
 * 小窗比例：直播固定 16:9；视频按当前片子的宽高比回转（竖屏片 9:16），
 * 且夹在系统允许的 1:2.39 ~ 2.39:1 之间，越界会抛 IllegalArgument。
 */
object PipEntry {

    enum class Kind { Live, Video }

    private const val ASPECT_MIN = 0.418f // 1 / 2.39
    private const val ASPECT_MAX = 2.39f

    @Volatile
    private var liveReady = false

    @Volatile
    private var videoReady = false

    /** 上一次报上来的视频比例（宽/高，null = 还没首帧） */
    @Volatile
    private var videoAspect: Float? = null

    fun setReady(kind: Kind, on: Boolean, aspect: Float? = null) {
        when (kind) {
            Kind.Live -> liveReady = on
            Kind.Video -> {
                videoReady = on
                videoAspect = aspect
            }
        }
    }

    fun ready(kind: Kind): Boolean = when (kind) {
        Kind.Live -> liveReady
        Kind.Video -> videoReady
    }

    /** 按 Home / 切应用：按设置页开关决定进不进，进了回 true */
    fun enterAuto(activity: Activity): Kind? {
        val kind = when {
            videoReady && PipPrefs.videoAuto() -> Kind.Video
            liveReady && PipPrefs.liveAuto() -> Kind.Live
            else -> null
        } ?: return null
        return if (enter(activity, kind)) kind else null
    }

    fun enter(activity: Activity, kind: Kind): Boolean {
        if (!ready(kind)) {
            YLog.w("pip", "没有画面，不进小窗（${kind.name}）")
            return false
        }
        if (activity.isFinishing || activity.isDestroyed || activity.isInPictureInPictureMode) {
            YLog.w("pip", "Activity 状态不适合进小窗（finishing=${activity.isFinishing} pip=${activity.isInPictureInPictureMode}）")
            return false
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            !activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            YLog.w("pip", "这台设备不支持系统画中画")
            return false
        }
        val builder = PictureInPictureParams.Builder()
        val aspect = when (kind) {
            Kind.Live -> 16f / 9f
            Kind.Video -> videoAspect ?: (16f / 9f)
        }
        // 小窗里的播放/暂停交给 PlayerView 自己的控件（进 PiP 时把 useController 打开），
        // 不再自建 RemoteAction：那套要一个常驻 BroadcastReceiver，还容易和媒体通知的控件打架。
        builder.setAspectRatio(Rational(ratio(aspect), 1_000_000))
        return runCatching { activity.enterPictureInPictureMode(builder.build()) }
            .onFailure { e -> YLog.w("pip", "进入画中画失败：${e.javaClass.simpleName} ${e.message}") }
            .getOrDefault(false)
            .also { ok -> YLog.i("pip", "进入画中画 ${kind.name} -> $ok 比例=${"%.3f".format(aspect)}") }
    }

    /**
     * 比例换算：`Rational` 要整数对，这里把宽比当分子、1_000_000 当分母再约分。
     * 先夹到系统支持的范围，避免「竖屏片 9:16 之外的比例」直接抛异常。
     */
    private fun ratio(aspect: Float): Int {
        val a = aspect.coerceIn(ASPECT_MIN, ASPECT_MAX)
        return (a * 1_000_000f).toInt()
    }
}
