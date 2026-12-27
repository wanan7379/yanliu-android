package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences

/**
 * 搜索历史：最多 8 条，新词置顶。
 * 用换行拼字符串而不是 StringSet——StringSet 不保序，chips 顺序会乱。
 *
 * `scope` 分开存（`music` / `live`）。清单里写的是「跟音乐搜索共用一份，别各存一份」——
 * 共用的是这一份存储与实现，**不是同一串词**：在音乐里搜「周杰伦」，直播页不该
 * 冒出「周杰伦」这种根本不成立的联想。所以按 scope 分命名空间，代码只此一份。
 */
object SearchHistory {
    private const val PREFS = "yanting_search_history"
    private const val KEY_PREFIX = "words"
    private const val MAX = 8

    /** 音乐搜索（默认，老调用点不用改） */
    const val MUSIC = "music"

    /** 直播搜索：搜的是直播间 / 主播名，和歌名不是一回事 */
    const val LIVE = "live"

    private fun key(scope: String) = "$KEY_PREFIX.$scope"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // 老版本只存了一个 "words"。分 scope 之后它会「消失」（还在盘上但没人读），
        // 所以启动时把它当成音乐历史搬一次，搬完删掉旧键。
        val legacy = prefs.getString(KEY_PREFIX, null)
        if (legacy != null) {
            if (!prefs.contains(key(MUSIC))) prefs.edit().putString(key(MUSIC), legacy).apply()
            prefs.edit().remove(KEY_PREFIX).apply()
        }
    }

    fun list(scope: String = MUSIC): List<String> =
        prefs.getString(key(scope), "").orEmpty().split('\n').filter { it.isNotBlank() }.take(MAX)

    fun add(word: String, scope: String = MUSIC) {
        val w = word.trim()
        if (w.isEmpty()) return
        val current = list(scope).toMutableList()
        current.remove(w)
        current.add(0, w)
        prefs.edit().putString(key(scope), current.take(MAX).joinToString("\n")).apply()
    }

    fun clear(scope: String = MUSIC) = prefs.edit().remove(key(scope)).apply()
}
