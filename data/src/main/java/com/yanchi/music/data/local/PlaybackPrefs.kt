package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences
import com.yanchi.music.data.model.Quality

/**
 * 播放偏好：默认音质。取流时按这个档位往下降级（见 Quality.fallbackChain），
 * 源不支持该档就退一档，不会因为设了「无损」就放不出来。
 */
object PlaybackPrefs {
    private const val PREFS = "yanting_playback_prefs"
    private const val KEY_QUALITY = "preferred_quality"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun quality(): Quality {
        val name = prefs.getString(KEY_QUALITY, null) ?: return Quality.EXHIGH
        return runCatching { Quality.valueOf(name) }.getOrDefault(Quality.EXHIGH)
    }

    fun setQuality(q: Quality) {
        prefs.edit().putString(KEY_QUALITY, q.name).apply()
    }
}
