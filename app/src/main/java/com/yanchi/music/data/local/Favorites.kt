package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences
import com.yanchi.music.data.model.Song
import org.json.JSONArray
import org.json.JSONObject

/**
 * 收藏（心形按钮的落点）：本机保存，键用 sourceId|id，只存标识不存直链。
 * 换源播放不影响收藏：收藏认的是这首歌的「来源 + id」。
 */
object Favorites {
    private const val PREFS = "yanting_favorites"
    private const val KEY_SONGS = "songs_json"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private fun keyOf(song: Song) = "${song.sourceId}|${song.id}"

    fun all(): Set<String> = prefs.getStringSet("ids", emptySet())?.toSet() ?: emptySet()

    fun has(song: Song): Boolean = keyOf(song) in all()

    fun count(): Int = all().size

    /**
     * 收藏列表要能点开来看、点了能播，所以除了 key 也要存一份元数据。
     * 直链（extra）故意不存：直链会过期，播放时按 sourceId+id 重新解析。
     */
    fun songs(): List<Song> {
        val raw = prefs.getString(KEY_SONGS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                Song(
                    id = o.optString("id"),
                    sourceId = o.optString("sourceId"),
                    title = o.optString("title"),
                    artist = o.optString("artist"),
                    album = o.optString("album"),
                    coverUrl = o.optString("coverUrl").takeIf { it.isNotBlank() && it != "null" },
                    durationMs = o.optLong("durationMs"),
                    extra = "",
                )
            }
        }.getOrElse { emptyList() }
    }

    private fun writeSongs(list: List<Song>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("sourceId", s.sourceId)
                put("title", s.title)
                put("artist", s.artist)
                put("album", s.album)
                put("coverUrl", s.coverUrl ?: "")
                put("durationMs", s.durationMs)
            })
        }
        prefs.edit().putString(KEY_SONGS, arr.toString()).apply()
    }

    /** 返回切换后的状态：true=已收藏 */
    fun toggle(song: Song): Boolean {
        val current = all().toMutableSet()
        val key = keyOf(song)
        val nowFavorite = if (key in current) {
            current.remove(key); false
        } else {
            current.add(key); true
        }
        val metas = songs().toMutableList()
        if (nowFavorite) {
            if (metas.none { keyOf(it) == key }) metas.add(0, song)
        } else {
            metas.removeAll { keyOf(it) == key }
        }
        writeSongs(metas)
        prefs.edit().putStringSet("ids", current).apply()
        return nowFavorite
    }
}
