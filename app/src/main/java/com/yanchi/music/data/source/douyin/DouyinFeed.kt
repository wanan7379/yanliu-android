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
    private val json = Json { ignoreUnknownKeys = true }

    data class Result(val items: List<MvItem>, val playUrls: Map<String, String>)

    fun parse(raw: String): Result {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse {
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
            items += MvItem(
                id = id,
                title = o["desc"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "抖音视频" },
                author = ((o["author"] as? JsonObject)?.get("nickname"))?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = cover,
                durationMs = video["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
                playCount = 0L,
                sourceId = "douyin",
            )
        }
        YLog.i("douyin", "feed 解析出 ${items.size} 条（含直链 ${plays.size}）")
        return Result(items, plays)
    }
}
