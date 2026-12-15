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

    /** 历史条目：歌 + 类型（song / audiobook / radio），历史页按类型分栏 */
    data class Entry(
        val song: Song,
        val kind: String = "song",
        /** 什么时候播的（epoch ms）；老数据没有就是 0，历史页按"排在前面的更新"兜底 */
        val ts: Long = 0L,
    )

    fun add(context: Context, song: Song, kind: String = "song") {
        val existing = entries(context).filterNot { it.song.sourceId == song.sourceId && it.song.id == song.id }
        val next = (listOf(Entry(song, kind, System.currentTimeMillis())) + existing).take(MAX)
        writeEntries(context, next)
    }

    fun entries(context: Context): List<Entry> {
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
                        Entry(
                            song = Song(
                                id = id,
                                sourceId = o.optString("sourceId"),
                                title = title,
                                artist = o.optString("artist"),
                                album = o.optString("album"),
                                coverUrl = o.optString("coverUrl").takeIf { it.isNotBlank() },
                                durationMs = o.optLong("durationMs"),
                                extra = o.optString("extra"),
                            ),
                            ts = o.optLong("ts"),
                            kind = o.optString("kind").ifBlank {
                                // 老数据没有 kind，就按源推
                                KindOf.source(o.optString("sourceId"))
                            },
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun list(context: Context): List<Song> = entries(context).map { it.song }

    fun listOld(context: Context): List<Song> {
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

    /**
     * 后补封面：历史里不少条目（夸克分享包、电台、CMS 站）本来就没封图，
     * 等 CoverResolver 找到真实封面后写回，下次进「最近播放」直接有图。
     */
    fun updateCover(context: Context, sourceId: String, id: String, coverUrl: String) {
        if (coverUrl.isBlank()) return
        val current = entries(context)
        val idx = current.indexOfFirst { it.song.sourceId == sourceId && it.song.id == id }
        if (idx < 0) return
        if (current[idx].song.coverUrl == coverUrl) return
        val next = current.toMutableList()
        next[idx] = current[idx].copy(song = current[idx].song.copy(coverUrl = coverUrl))
        writeEntries(context, next)
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    private fun writeEntries(context: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            val s = e.song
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
                    put("kind", e.kind)
                    put("ts", e.ts)
                }
            )
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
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
