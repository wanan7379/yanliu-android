package com.yanchi.music.data.local

import android.content.Context
import com.yanchi.music.data.model.Song
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地播放历史。只记录能真实展示的内容，不做云端同步。
 * 最多保留 60 条，重复曲目提到最前。
 */
object PlayHistory {
    private const val PREF = "yanting_history"
    private const val KEY = "songs"
    private const val MAX = 60

    fun add(context: Context, song: Song) {
        val existing = list(context).filterNot { it.sourceId == song.sourceId && it.id == song.id }
        val next = (listOf(song) + existing).take(MAX)
        write(context, next)
    }

    fun list(context: Context): List<Song> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val title = o.optString("title")
                    if (id.isBlank() || title.isBlank()) continue
                    add(
                        Song(
                            id = id,
                            sourceId = o.optString("sourceId"),
                            title = title,
                            artist = o.optString("artist"),
                            album = o.optString("album"),
                            coverUrl = o.optString("coverUrl").takeIf { it.isNotBlank() },
                            durationMs = o.optLong("durationMs"),
                            extra = o.optString("extra"),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    private fun write(context: Context, songs: List<Song>) {
        val arr = JSONArray()
        songs.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("sourceId", s.sourceId)
                    put("title", s.title)
                    put("artist", s.artist)
                    put("album", s.album)
                    put("coverUrl", s.coverUrl ?: "")
                    put("durationMs", s.durationMs)
                    put("extra", s.extra)
                }
            )
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
