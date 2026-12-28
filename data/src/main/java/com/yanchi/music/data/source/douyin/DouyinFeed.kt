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
 * 原始 JSON 来自 [com.yanchi.music.data.source.douyin.DouyinWeb.feedJson]（页面里 fetch tab/feed 拿的，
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
    /**
     * 点赞量。抖音的 `statistics.digg_count` 是稳定的（同一批 20 条全有值），
     * 而 `play_count` 恒 0 —— 所以卡片在抖音这条上必须能退回点赞。
     */
    private fun likeCountOf(o: JsonObject): Long {
        val stat = ((o["statistics"] as? JsonObject)
            ?: (o["aweme_info"] as? JsonObject)?.get("statistics") as? JsonObject
            ?: return 0L)
        return stat["digg_count"]?.jsonPrimitive?.longOrNull
            ?: stat["digg_count"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: 0L
    }

    private fun playCountOf(o: JsonObject): Long {
        val stat = ((o["statistics"] as? JsonObject)
            ?: (o["aweme_info"] as? JsonObject)?.get("statistics") as? JsonObject
            ?: (o["video"] as? JsonObject)?.get("stats") as? JsonObject
            ?: (o["stats"] as? JsonObject)
            ?: return 0L)
        val keys = listOf("play_count", "video_play_count", "play_cnt", "play_count_str")
        for (k in keys) {
            stat[k]?.let { v ->
                // 抖音有的端把数字包成字符串（"1234" 或 "1.2w"），能直解的直解，带万字的不猜
                val n = v.jsonPrimitive.let { p ->
                    p.longOrNull ?: p.contentOrNull?.let { c ->
                        c.toLongOrNull() ?: if (c.endsWith("w") || c.endsWith("W")) {
                            c.dropLast(1).toDoubleOrNull()?.let { (it * 10_000).toLong() }
                        } else null
                    }
                }
                if (n != null && n > 0) return n
            }
        }
        return 0L
    }

    /**
     * 诊断一行：把「播放量到底读到了什么」原样记下来。
     * 2026-12-15 真机日志连续两次都是「播放量 0/20」、而 `statistics` 里明明有 `play_count` 字段，
     * 说明要么值是 0（web 端不给真播放量），要么类型/层级不是我们以为的那个。不猜，打原始值。
     */
    private fun statsProbe(o: JsonObject): String {
        val stat = (o["statistics"] as? JsonObject)
            ?: (o["aweme_info"] as? JsonObject)?.get("statistics") as? JsonObject
        val direct = stat?.get("play_count")?.let { it.toString().take(24) } ?: "缺"
        val vid = (o["video"] as? JsonObject)?.get("play_count")?.let { it.toString().take(16) } ?: "缺"
        return "statistics.play_count=$direct / video.play_count=$vid"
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
                likeCount = likeCountOf(o),
                // 必须是注册 id（"soda"）。以前这里写 "douyin"，而 DouyinSource.id 是 "soda"，
                // SourceRegistry.video("douyin") 查不到源 → 视频流里每条抖音都 resolve 返回 null
                // → 界面「这条取不到可播地址：直链播不动」。feed 有直链也播不了，就是这个（0.24.5 真机）。
                sourceId = DouyinSource.ID,
            )
        }
        // 播放量不是每条都稳定给：先看一眼这一批里 statistics 长什么样，
        // 免得又出现「永远是 0 播放」却没人知道是字段没了还是真没数据
        val first = arr.mapNotNull { it as? JsonObject }.firstOrNull()
        val sample = arr.mapNotNull { it as? JsonObject }
            .firstOrNull { it["statistics"] is JsonObject }
            ?.let { (it["statistics"] as JsonObject).keys.joinToString(",") }
        val got = items.count { it.playCount > 0 }
        YLog.i(
            "douyin",
            "feed 解析出 ${items.size} 条（含直链 ${plays.size}），播放量 $got/" + items.size +
                "，点赞 ${items.count { it.likeCount > 0 }}/" + items.size +
                (if (sample != null) "；statistics 字段: $sample" else "；没有 statistics 字段"),
        )
        if (items.isNotEmpty() && got == 0) {
            YLog.w(
                "douyin",
                "这一批播放量全 0，原始值：" + (first?.let { statsProbe(it) } ?: "首条不是对象") +
                    " —— 若确实是 0，就是 web feed 不给播放量，不是解析错",
            )
        }
        return Result(items, plays)
    }
}
