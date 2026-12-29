package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences

/**
 * 画中画（系统小窗）的两个自动开关。
 *
 * 默认都**开**：以前的直播是硬编码「按 Home 就进小窗」，用户没法关；
 * 视频流那侧压根没有。现在两条各一个开关，设置页改完立刻生效
 * （`PipEntry` 每次判断都现读，不缓存）。
 */
object PipPrefs {
    private const val PREFS = "yanting_pip_prefs"
    private const val KEY_LIVE = "pip_live_auto"
    private const val KEY_VIDEO = "pip_video_auto"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** 直播：按 Home / 切到别的应用时进小窗 */
    fun liveAuto(): Boolean = prefs.getBoolean(KEY_LIVE, true)

    fun setLiveAuto(on: Boolean) {
        prefs.edit().putBoolean(KEY_LIVE, on).apply()
    }

    /** 视频（视频流 / 全屏播放页）：按 Home / 切到别的应用时进小窗 */
    fun videoAuto(): Boolean = prefs.getBoolean(KEY_VIDEO, true)

    fun setVideoAuto(on: Boolean) {
        prefs.edit().putBoolean(KEY_VIDEO, on).apply()
    }
}
