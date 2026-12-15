package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.MvItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import com.yanchi.music.core.json.AppJson

/**
 * 抖音推荐流的解析。
 *
 * 原始 JSON 来自 [com.yanchi.music.core.bridge.HiddenWeb.douyinFeedJson]（页面里 fetch tab/feed 拿的，
 * 实测 200 / 175KB / 20 条）。这里只挑要用的：
 *   aweme_id、desc、author.nickname、video.cover.url_list[0]、
 *   video.duration（毫秒）、video.play_addr_h264.url_list[0]（H.264 直链，ExoPlayer 能直接吃）。
 * aweme_type=101 是图文帖，直接丢掉。
 */
object DouyinFeed {

    data class Result(val items: List<MvItem>, val playUrls: Map<String, String>)

    /**
     * 播放量。抖音把它塞在 `statistics` 里，字段名按端不同：
     * web 端常是 `play_count`，个别接口给 `video_play_count`；
     * 也有接口把 statistics 序列化成字符串再塞回来，这里顺手解一层。
     * 一个都读不到就返回 0 —— 不编数字。
     */
    private fun playCountOf(o: JsonObject): Long {
        val stat = ((o["statistics"] as? JsonObject)
            ?: (o["aweme_info"] as? JsonObject)?.get("statistics") as? JsonObject
            ?: (o["stats"] as? JsonObject))
            ?: return 0L
        val keys = listOf("play_count", "video_play_count", "play_cnt")
        for (k in keys) {
            stat[k]?.jsonPrimitive?.longOrNull?.let { if (it > 0) return it }
        }
        return 0L
    }

    fun parse(raw: String): Result {
        val root = runCatching { AppJson.parseToJsonElement(raw).jsonObject }.getOrElse {
            YLog.w("douyin", "feed 不是 JSON: ${raw.take(80)}")
            return Result(emptyList(), emptyMap())
        }
        val arr = (root["aweme_list"] as? JsonArray) ?: return Result(emptyList(), emptyMap())
        val items = mutableListOf<MvItem>()
        val plays = mutableMapOf<String, String>()
        arr.mapNotNull { it as? JsonObject }.forEach { o ->
            val id = o["aweme_id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            if (o["aweme_type"]?.jsonPrimitive?.intOrNull == 101) return@forEach
            val video = o["video"] as? JsonObject ?: return@forEach
            val cover = ((video["cover"] as? JsonObject)?.get("url_list") as? JsonArray)
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull
            val play = ((video["play_addr_h264"] as? JsonObject)?.get("url_list") as? JsonArray)
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull
                ?: ((video["play_addr"] as? JsonObject)?.get("url_list") as? JsonArray)
                    ?.firstOrNull()?.jsonPrimitive?.contentOrNull
            if (play.isNullOrBlank()) return@forEach
            plays[id] = play
            val author = o["author"] as? JsonObject
            items += MvItem(
                id = id,
                title = o["desc"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "抖音视频" },
                author = author?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty(),
                authorSecUid = author?.get("sec_uid")?.jsonPrimitive?.contentOrNull.orEmpty(),
                authorAvatar = ((author?.get("avatar_thumb") as? JsonObject)?.get("url_list") as? JsonArray)
                    ?.firstOrNull()?.jsonPrimitive?.contentOrNull, 
                coverUrl = cover,
                durationMs = video["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
                playCount = playCountOf(o),
                sourceId = "douyin",
            )
        }
        // 播放量不是每条都稳定给：先看一眼这一批里 statistics 长什么样，
        // 免得又出现「永远是 0 播放」却没人知道是字段没了还是真没数据
        val sample = arr.mapNotNull { it as? JsonObject }
            .firstOrNull { it["statistics"] is JsonObject }
            ?.let { (it["statistics"] as JsonObject).keys.joinToString(",") }
        YLog.i(
            "douyin",
            "feed 解析出 ${items.size} 条（含直链 ${plays.size}），播放量 " +
                items.count { it.playCount > 0 } + "/" + items.size +
                (if (sample != null) "；statistics 字段: $sample" else "；没有 statistics 字段"),
        )
        return Result(items, plays)
    }
}
