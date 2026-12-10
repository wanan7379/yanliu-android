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

    fun add(context: Context, mv: MvItem) {
        val existing = list(context).filterNot { it.sourceId == mv.sourceId && it.id == mv.id }
        write(context, (listOf(mv) + existing).take(MAX))
    }

    fun list(context: Context): List<MvItem> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isBlank()) continue
                    add(
                        MvItem(
                            id = id,
                            title = o.optString("title"),
                            author = o.optString("author"),
                            coverUrl = o.optString("coverUrl").takeIf { it.isNotBlank() },
                            durationMs = o.optLong("durationMs"),
                            playCount = o.optLong("playCount"),
                            sourceId = o.optString("sourceId"),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    private fun write(context: Context, list: List<MvItem>) {
        val arr = JSONArray()
        list.forEach { m ->
            arr.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("title", m.title)
                    put("author", m.author)
                    put("coverUrl", m.coverUrl ?: "")
                    put("durationMs", m.durationMs)
                    put("playCount", m.playCount)
                    put("sourceId", m.sourceId)
                }
            )
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
