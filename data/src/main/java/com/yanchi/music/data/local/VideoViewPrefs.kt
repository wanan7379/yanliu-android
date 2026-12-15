package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences
import com.yanchi.music.data.model.VideoScale

/** 视频视窗的填充模式：记在本地，下次进播放页还是上次选的那一档 */
object VideoViewPrefs {
    private const val PREFS = "yanting_video_view_prefs"
    private const val KEY_SCALE = "video_scale"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun scale(): VideoScale {
        val name = prefs.getString(KEY_SCALE, null) ?: return VideoScale.AUTO
        return runCatching { VideoScale.valueOf(name) }.getOrDefault(VideoScale.AUTO)
    }

    fun setScale(s: VideoScale) {
        prefs.edit().putString(KEY_SCALE, s.name).apply()
    }
}
