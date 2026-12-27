package com.yanchi.music.data.social

import com.yanchi.music.core.json.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * 表情分组表的磁盘格式（`groups.json`）：`[{"id":"…","name":"…","codes":["[笑哭]",…]}]`。
 *
 * 为什么单独一个文件而不并进 `panel.json`：`panel.json` 是「码 → 远端图」的拍平表，
 * 7 天缓存期间不改；分组是「选表情」才要的结构，旧版本缓存里没有它，独立成文件就能
 * 只补这一个而不作废图缓存。解码失败一律返回空表 —— 上层会退回单组「全部」。
 */
internal object EmoteGroupCodec {
    internal fun decode(text: String): List<EmoteGroup> = runCatching {
        val arr = AppJson.parseToJsonElement(text).jsonArray
        arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val codes = (o["codes"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            if (name.isBlank() || codes.isEmpty()) null else EmoteGroup(id, name, codes)
        }
    }.getOrDefault(emptyList())

    internal fun encode(groups: List<EmoteGroup>): String = buildString {
        append('[')
        groups.forEachIndexed { i, g ->
            if (i > 0) append(',')
            append("{\"id\":\"").append(esc(g.id)).append("\",")
            append("\"name\":\"").append(esc(g.name)).append("\",")
            append("\"codes\":[")
            g.codes.forEachIndexed { j, c ->
                if (j > 0) append(',')
                append('"').append(esc(c)).append('"')
            }
            append("]}")
        }
        append(']')
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
