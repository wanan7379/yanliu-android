package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences
import com.yanchi.music.data.model.Song

/**
 * 收藏（心形按钮的落点）：本机保存，键用 sourceId|id，只存标识不存直链。
 * 换源播放不影响收藏：收藏认的是这首歌的「来源 + id」。
 */
object Favorites {
    private const val PREFS = "yanting_favorites"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private fun keyOf(song: Song) = "${song.sourceId}|${song.id}"

    fun all(): Set<String> = prefs.getStringSet("ids", emptySet())?.toSet() ?: emptySet()

    fun has(song: Song): Boolean = keyOf(song) in all()

    fun count(): Int = all().size

    /** 返回切换后的状态：true=已收藏 */
    fun toggle(song: Song): Boolean {
        val current = all().toMutableSet()
        val key = keyOf(song)
        val nowFavorite = if (key in current) {
            current.remove(key); false
        } else {
            current.add(key); true
        }
        prefs.edit().putStringSet("ids", current).apply()
        return nowFavorite
    }
}
