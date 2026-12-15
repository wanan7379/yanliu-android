package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.DanmakuCue
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 抖音弹幕。
 *
 * 这条**不需要签名**——2026-12-15 实测，只要参数里有 `danmaku_type=0` + `item_id`，
 * 裸 HTTP（无 cookie、无 msToken、无 a_bogus）就回 200：
 *
 * ```
 * GET https://www.douyin.com/aweme/v1/web/danmaku/list/
 *     ?device_platform=webapp&aid=6383&aweme_id=<id>&offset=<序号>&limit=50
 *     &danmaku_type=0&item_id=<id>
 * ```
 *
 * `offset` 是**已取条数**（不是时间）。实测同一视频（aweme_id 7716862028702730186，72 秒）：
 * offset=0 → 239 条（offset_time 0–10387）、offset=239 → 233 条（8278–21258）、
 * 依次到 1217 → 199 条（53020–71756）→ has_more=false，去重后 1,206 条，与详情里
 * `danmaku_control.danmaku_cnt=1206` 完全对得上；`offset_time` 单位是毫秒，最大 71756 ≈ 视频 72 秒。
 *
 * 所以这里只做「按 offset 翻页 + 去重」，不猜任何字段。
 */
object DouyinBarrage {

    private const val API = "https://www.douyin.com/aweme/v1/web/danmaku/list/"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; PGT-AN10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    /**
     * 拉一条视频的弹幕。[maxPages] 默认 8 页（每页 200~250 条），够覆盖一部几分钟的短视频；
     * 拉到的条数会和详情里的 `danmaku_cnt` 对照，日志里直接打出来。
     */
    suspend fun list(awemeId: String, maxPages: Int = 8): List<DanmakuCue> {
        if (awemeId.isBlank()) return emptyList()
        val out = ArrayList<DanmakuCue>(600)
        val seen = HashSet<String>()
        var offset = 0
        var pages = 0
        while (pages < maxPages) {
            val json = runCatching { page(awemeId, offset) }.getOrNull() ?: break
            val arr = runCatching {
                AppJson.parseToJsonElement(json).jsonObject["danmaku_list"]?.jsonArray
            }.getOrNull() ?: break
            if (arr.isEmpty()) break
            var added = 0
            arr.forEach { el ->
                val o = el.jsonObject
                val id = o["danmaku_id"]?.jsonPrimitive?.contentOrNull
                    ?: o["danmaku_id"]?.jsonPrimitive?.longOrNull?.toString()
                if (id != null && !seen.add(id)) return@forEach
                val text = o["text"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                if (text.isBlank()) return@forEach
                val t = o["offset_time"]?.jsonPrimitive?.longOrNull ?: 0L
                out.add(DanmakuCue(timeMs = t, text = text))
                added++
            }
            offset += arr.size
            pages++
            val more = hasMore(json)
            if (!more) break
            if (added == 0) break
        }
        YLog.i("douyin", "弹幕 aweme=$awemeId ${pages} 页 -> ${out.size} 条（去重后）")
        return out
    }

    private fun hasMore(json: String): Boolean = runCatching {
        val v = AppJson.parseToJsonElement(json).jsonObject["has_more"]?.jsonPrimitive
        v?.contentOrNull == "true" || v?.intOrNull == 1
    }.getOrDefault(false)

    private suspend fun page(awemeId: String, offset: Int): String = Http.call(
        "$API?device_platform=webapp&aid=6383&channel=channel_pc_web" +
            "&aweme_id=$awemeId&offset=$offset&limit=50&danmaku_type=0&item_id=$awemeId",
        headers = mapOf(
            "User-Agent" to UA,
            "Referer" to "https://www.douyin.com/",
            "Accept" to "application/json, text/plain, */*",
        ),
        raw = true,
    ) { resp ->
        if (!resp.isSuccessful) error("弹幕 HTTP ${resp.code}")
        resp.body.string()
    }
}
