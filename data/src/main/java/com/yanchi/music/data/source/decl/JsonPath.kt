package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.SourceSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * JSON 路径取值。不引第三方库，就这几行。
 *
 * 从 `SourceConfig.kt` 挪出来的：它跟「配置长什么样」无关，只是一个饭碗大小的
 * JSON 查询器，`DeclText` 取字段失败时也顺着这里往上找路径。
 */
/** JSON 里的路径取值。不引第三方库，就这几行。 */
object JsonPath {

    /** `data.resultList` / `a.b[0].c` / `list[2]` / `artist[*].name`（整列，回一个数组） */
    fun pick(root: JsonElement, path: String): JsonElement? {
        val w = path.indexOf("[*]")
        if (w < 0) return pickOne(root, path)
        val head = path.substring(0, w).trim()
        val arr = (if (head.isEmpty()) root else pickOne(root, head)) as? JsonArray ?: return null
        val rest = path.substring(w + 3).trimStart('.')
        if (rest.isEmpty()) return arr
        return JsonArray(arr.mapNotNull { pick(it, rest) })
    }

    private fun pickOne(root: JsonElement, path: String): JsonElement? {
        var cur: JsonElement = root
        for (raw in path.split('.')) {
            val seg = raw.trim()
            if (seg.isEmpty()) continue
            val br = seg.indexOf('[')
            val key = if (br >= 0) seg.substring(0, br) else seg
            if (key.isNotEmpty()) {
                cur = (cur as? JsonObject)?.get(key) ?: return null
            }
            var pos = if (br >= 0) br else seg.length
            while (pos < seg.length) {
                val l = seg.indexOf('[', pos)
                if (l < 0) break
                val r = seg.indexOf(']', l)
                if (r < 0) return null
                val n = seg.substring(l + 1, r).trim().toIntOrNull() ?: return null
                cur = (cur as? JsonArray)?.getOrNull(n) ?: return null
                pos = r + 1
            }
        }
        return cur
    }

    /** 标量取值；`a|b|c` 依次试，返回第一个非空 */
    fun text(el: JsonElement, spec: String?): String? {
        if (spec.isNullOrBlank()) return null
        for (p in spec.split('|')) {
            val v = pick(el, p.trim()) as? JsonPrimitive ?: continue
            val s = v.contentOrNull
            if (!s.isNullOrBlank()) return s
        }
        return null
    }
}

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
internal fun JsonObject.arr(k: String): JsonArray? = this[k] as? JsonArray

internal fun JsonObject.strList(k: String): List<String> =
    arr(k)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

internal fun JsonObject.map(k: String): Map<String, String> =
    obj(k)?.entries
        ?.mapNotNull { (key, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { key to it } }
        ?.toMap()
        ?: emptyMap()
