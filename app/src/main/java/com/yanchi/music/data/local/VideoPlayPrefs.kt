package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences

/**
 * 视频播放的个人偏好：默认倍速 + 要不要记住上次选的画质。
 *
 * 视窗填充模式早就在 [VideoViewPrefs] 里持久化了，这里只补剩下两件——
 * 以前倍速每条视频都要重选、画质每次都从最高档开始（B14）。
 */
object VideoPlayPrefs {
    private const val PREFS = "yanting_video_play_prefs"
    private const val KEY_SPEED = "default_speed"
    private const val KEY_REMEMBER_Q = "remember_quality"
    private const val KEY_Q_LABEL = "last_quality_label"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** 默认倍速：没选过就是 1x */
    fun speed(): Float = if (::prefs.isInitialized) prefs.getFloat(KEY_SPEED, 1f) else 1f

    fun setSpeed(v: Float) {
        if (::prefs.isInitialized) prefs.edit().putFloat(KEY_SPEED, v).apply()
    }

    /** 是否记住上次选的画质档（默认开） */
    fun rememberQuality(): Boolean =
        if (::prefs.isInitialized) prefs.getBoolean(KEY_REMEMBER_Q, true) else true

    fun setRememberQuality(on: Boolean) {
        if (::prefs.isInitialized) prefs.edit().putBoolean(KEY_REMEMBER_Q, on).apply()
    }

    /** 上次选的画质档名（源给的 label，如「1080P」）；null = 没记过 */
    fun qualityLabel(): String? =
        if (::prefs.isInitialized) prefs.getString(KEY_Q_LABEL, null)?.takeIf { it.isNotBlank() } else null

    fun setQualityLabel(label: String) {
        if (::prefs.isInitialized) prefs.edit().putString(KEY_Q_LABEL, label).apply()
    }

    fun clearQualityLabel() {
        if (::prefs.isInitialized) prefs.edit().remove(KEY_Q_LABEL).apply()
    }
}
