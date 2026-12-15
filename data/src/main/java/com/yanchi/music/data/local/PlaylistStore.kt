package com.yanchi.music.data.local

import android.content.Context
import com.yanchi.music.data.model.Song
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 本机歌单（汽水那种「加歌单」的落点）。
 *
 * 只存在本地 SharedPreferences 里，不冒充云端；导出成 JSON 方便换机/备份，
 * 导入时按歌单名合并，同名不覆盖，另建一个「名字 (2)」。
 */
object PlaylistStore {
    private const val PREF = "yanting_playlists"
    private const val KEY = "lists"
    private const val MAX_LISTS = 60
    private const val MAX_SONGS = 500

    data class Playlist(
        val id: String,
        val name: String,
        val songs: List<Song>,
        val createdAt: Long,
    )

    fun all(context: Context): List<Playlist> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    add(
                        Playlist(
                            id = id,
                            name = o.optString("name").ifBlank { "未命名歌单" },
                            songs = readSongs(o.optJSONArray("songs")),
                            createdAt = o.optLong("createdAt"),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun get(context: Context, id: String): Playlist? = all(context).firstOrNull { it.id == id }

    fun create(context: Context, name: String): Playlist {
        val trimmed = name.trim().ifBlank { "新建歌单" }
        val list = Playlist(UUID.randomUUID().toString().take(8), uniqueName(all(context), trimmed), emptyList(), System.currentTimeMillis())
        write(context, (all(context) + list).take(MAX_LISTS))
        return list
    }

    fun rename(context: Context, id: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        write(context, all(context).map { if (it.id == id) it.copy(name = trimmed) else it })
    }

    fun delete(context: Context, id: String) {
        write(context, all(context).filterNot { it.id == id })
    }

    /** @return 加没加进去（重复的不重复加） */
    fun addSong(context: Context, id: String, song: Song): Boolean {
        var added = false
        write(context, all(context).map { pl ->
            if (pl.id != id) return@map pl
            if (pl.songs.any { it.sourceId == song.sourceId && it.id == song.id }) return@map pl
            added = true
            pl.copy(songs = (pl.songs + song).take(MAX_SONGS))
        })
        return added
    }

    fun removeSong(context: Context, id: String, song: Song) {
        write(context, all(context).map { pl ->
            if (pl.id != id) pl
            else pl.copy(songs = pl.songs.filterNot { it.sourceId == song.sourceId && it.id == song.id })
        })
    }

    /** 导出：所有歌单 + 歌（JSON），和登录态导出同一套思路，贴得进剪贴板 */
    fun exportJson(context: Context): String {
        val root = JSONObject()
        root.put("kind", "yanting-playlists")
        root.put("version", 1)
        val arr = JSONArray()
        all(context).forEach { pl ->
            arr.put(
                JSONObject().apply {
                    put("name", pl.name)
                    put("createdAt", pl.createdAt)
                    put("songs", songsToJson(pl.songs))
                }
            )
        }
        root.put("playlists", arr)
        return root.toString()
    }

    /** @return ok to 提示文案 */
    fun importJson(context: Context, text: String): Pair<Boolean, String> {
        val root = runCatching { JSONObject(text.trim()) }.getOrNull()
            ?: return false to "不是合法的 JSON"
        val arr = root.optJSONArray("playlists") ?: return false to "里面没有 playlists 字段"
        val existing = all(context).toMutableList()
        var added = 0
        var songs = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").ifBlank { "导入的歌单" }
            val list = readSongs(o.optJSONArray("songs"))
            val same = existing.firstOrNull { it.name == name }
            if (same != null) {
                // 同名：把歌并进去，不覆盖原有内容
                val merged = (same.songs + list).distinctBy { it.sourceId + it.id }.take(MAX_SONGS)
                songs += merged.size - same.songs.size
                existing[existing.indexOf(same)] = same.copy(songs = merged)
            } else {
                existing += Playlist(UUID.randomUUID().toString().take(8), uniqueName(existing, name), list, System.currentTimeMillis())
                added++
                songs += list.size
            }
        }
        write(context, existing.take(MAX_LISTS))
        return true to "导入 $added 个新歌单，新增 $songs 首"
    }

    private fun uniqueName(lists: List<Playlist>, name: String): String {
        if (lists.none { it.name == name }) return name
        var i = 2
        while (lists.any { it.name == "$name ($i)" }) i++
        return "$name ($i)"
    }

    private fun readSongs(arr: JSONArray?): List<Song> {
        arr ?: return emptyList()
        val out = mutableListOf<Song>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val title = o.optString("title")
            if (id.isBlank() || title.isBlank()) continue
            out += Song(
                id = id,
                sourceId = o.optString("sourceId"),
                title = title,
                artist = o.optString("artist"),
                album = o.optString("album"),
                coverUrl = o.optString("coverUrl").takeIf { it.isNotBlank() },
                durationMs = o.optLong("durationMs"),
                extra = o.optString("extra"),
            )
        }
        return out
    }

    private fun songsToJson(songs: List<Song>): JSONArray {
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
        return arr
    }

    private fun write(context: Context, lists: List<Playlist>) {
        val arr = JSONArray()
        lists.forEach { pl ->
            arr.put(
                JSONObject().apply {
                    put("id", pl.id)
                    put("name", pl.name)
                    put("createdAt", pl.createdAt)
                    put("songs", songsToJson(pl.songs))
                }
            )
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY, arr.toString()).apply()
    }
}
