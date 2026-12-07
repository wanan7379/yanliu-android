package com.yanchi.music.core.source

import android.content.Context
import android.content.SharedPreferences

/** 哪些源参与搜索。默认全开，用户可在「音源中心」关掉慢的/不常用的 */
object SourceToggle {
    private const val PREFS = "yanting_sources"
    @Volatile private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) synchronized(this) {
            if (prefs == null) prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    fun isEnabled(id: String): Boolean = prefs?.getBoolean(id, true) ?: true

    fun setEnabled(id: String, enabled: Boolean) {
        prefs?.edit()?.putBoolean(id, enabled)?.apply()
    }
}
