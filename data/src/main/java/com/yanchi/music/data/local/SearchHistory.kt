package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences

/**
 * 搜索历史：最多 8 条，新词置顶。
 * 用换行拼字符串而不是 StringSet——StringSet 不保序，chips 顺序会乱。
 */
object SearchHistory {
    private const val PREFS = "yanting_search_history"
    private const val KEY = "words"
    private const val MAX = 8
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun list(): List<String> =
        prefs.getString(KEY, "").orEmpty().split('\n').filter { it.isNotBlank() }.take(MAX)

    fun add(word: String) {
        val w = word.trim()
        if (w.isEmpty()) return
        val current = list().toMutableList()
        current.remove(w)
        current.add(0, w)
        prefs.edit().putString(KEY, current.take(MAX).joinToString("\n")).apply()
    }

    fun clear() = prefs.edit().remove(KEY).apply()
}
