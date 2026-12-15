package com.yanchi.music.data.local

import android.content.Context
import com.yanchi.music.data.model.MvItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * 视频类播放历史（MV 栏点开的、视频流滑到的）。
 *
 * 视频不走播放器，所以「最近播放」那条链路上天生没有它；单独存一份，
 * 历史页的「视频」分类从这里取。最多 60 条，重复提到最前。
 */
object MvHistory {
    private const val PREF = "yanting_mv_history"
    private const val KEY = "mvs"
    private const val MAX = 60

    /** 带时间戳的一条：历史页「全部」要按时间混排，光有顺序不够 */
    data class Record(val mv: MvItem, val ts: Long = 0L)

    fun add(context: Context, mv: MvItem) {
        val existing = records(context).filterNot { it.mv.sourceId == mv.sourceId && it.mv.id == mv.id }
        write(context, (listOf(Record(mv, System.currentTimeMillis())) + existing).take(MAX))
    }

    fun records(context: Context): List<Record> = load(context)

    private fun load(context: Context): List<Record> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return emptyList()
        val now = System.currentTimeMillis()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isBlank()) continue
                    add(
                        Record(
                            MvItem(
                                id = id,
                                title = o.optString("title"),
                                author = o.optString("author"),
                                coverUrl = o.optString("coverUrl").takeIf { it.isNotBlank() },
                                durationMs = o.optLong("durationMs"),
                                playCount = o.optLong("playCount"),
                                sourceId = o.optString("sourceId"),
                            ),
                            // 老数据没 ts：按位置倒推，仍保证"新的在前"
                            o.optLong("ts").takeIf { it > 0 } ?: (now - i * 600_000L),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun list(context: Context): List<MvItem> = records(context).map { it.mv }

    fun clear(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    private fun write(context: Context, list: List<Record>) {
        val arr = JSONArray()
        list.forEach { r ->
            val m = r.mv
            arr.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("title", m.title)
                    put("author", m.author)
                    put("coverUrl", m.coverUrl ?: "")
                    put("durationMs", m.durationMs)
                    put("playCount", m.playCount)
                    put("sourceId", m.sourceId)
                    put("ts", r.ts)
                }
            )
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
