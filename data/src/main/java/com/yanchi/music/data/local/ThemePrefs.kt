package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences

/**
 * 外观：只有「深色 / 浅色」两档，默认深色（汽水那种暗黑风）。
 * 存本地，重进 App 保持上次选的那一档。
 */
object ThemePrefs {
    private const val PREFS = "yanting_theme_prefs"
    private const val KEY_DARK = "dark"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun isDark(): Boolean = prefs.getBoolean(KEY_DARK, true)

    fun setDark(dark: Boolean) {
        prefs.edit().putBoolean(KEY_DARK, dark).apply()
    }
}
