package com.yanchi.music.data.source.qingting

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.AlbumHit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 蜻蜓的「发现页导航」：分类树 + 分类内容 + 地区电台。
 *
 * 搜索、频道页、节目直链、直播流都已经在 `assets/sources/qingting.json`（声明式），
 * 这个类只剩下框架表达不了的那部分——**发现页的结构**：
 *
 *  - 听书 tab 是「分类 chips + 每类若干个模块」的多段结构（`categories/new` 一次回 10 个模块）
 *  - 电台 tab 是「地区筛选 + 按地区取列表」（`radio/filter` 给地区树，`radiopage/list` 按地区取）
 *
 * 这两样不是「一个列表」，硬塞进配置层会让它长成一个页面描述语言。所以源能力走配置、
 * 页面结构留在这里，对齐 lizhi 那次「主播树压成热词流」时定下的口径：能通用化的迁走，
 * 站点特有的导航不迁。
 */
object QingtingDiscover {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/142.0.0.0 Mobile Safari/537.36"

    private val headers = mapOf(
        "User-Agent" to UA,
        "Referer" to "https://www.qingting.fm/",
        "Accept" to "application/json, text/plain, */*",
    )

    /** 听书的子分类：id 全部来自首页 sections 的真实分类（小说/儿童故事/文化/情感故事/教育/历史/脱口秀/评书） */
    val BOOK_CATS = listOf(
        "小说" to "521",
        "儿童故事" to "1599",
        "文化" to "3613",
        "情感故事" to "529",
        "教育" to "537",
        "历史" to "531",
        "脱口秀" to "3251",
        "评书" to "3496",
    )

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val resp = Http.newCall(url, headers).execute()
        resp.use {
            if (!it.isSuccessful) error("HTTP ${it.code}")
            it.body.string()
        }
    }

    /**
     * 听书子分类的完整内容。
     *
     * 实测 2026-12-10：`GET https://webapi.qingting.fm/api/mobile/categories/new/<catId>?sex=female`
     * → {banner, recommend:[10 个模块]}，每个模块 data = {title:"今日必听"/"更多小说"…, layout, data:[6 条或 200 条]}
     * 每条：{title, recWords, imgUrl, playCnt, programCnt, link:{type:"Channel", content:"424082"}}，
     * link.content 就是频道 id，可直接进频道详情。
     * 体积不小（小说分类 181KB），所以按需拉：切到哪个子分类才请求哪个。
     */
    suspend fun categoryContent(catId: String, sex: String = "female"): List<Pair<String, List<AlbumHit>>> {
        val body = runCatching {
            get("https://webapi.qingting.fm/api/mobile/categories/new/$catId?sex=$sex")
        }.getOrElse {
            YLog.w("qingting", "分类内容拉取失败 $catId: ${it.message}")
            return emptyList()
        }
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return emptyList()
        val rec = root["recommend"] as? JsonArray ?: return emptyList()
        return rec.mapNotNull { it as? JsonObject }.mapNotNull { m ->
            val data = m["data"] as? JsonObject ?: return@mapNotNull null
            val title = data["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val items = (data["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                ?.mapNotNull { it.toCatChannel() }.orEmpty()
            if (items.isEmpty()) null else title to items
        }.also { YLog.i("qingting", "分类内容 $catId -> ${it.size} 组，共 ${it.sumOf { p -> p.second.size }} 条") }
    }

    /**
     * 发现页「听书」的热销榜。
     *
     * 实测 2026-12-10：`GET https://webapi.qingting.fm/api/mobile/rank/hotSaleWeekly`
     * → {"rankinglist":[{title,imgUrl,desc,programCount,playCount,clout,type:"channel",urlScheme:"/vchannels/440290"}]}
     * 一次 30 条，`?page=2` 返回同一份（没有分页参数），所以这一栏是「一次拉完」的热榜。
     */
    suspend fun hotBooks(limit: Int = 30): List<AlbumHit> {
        val body = runCatching { get("https://webapi.qingting.fm/api/mobile/rank/hotSaleWeekly") }
            .getOrElse {
                YLog.w("qingting", "热销榜拉取失败: ${it.message}")
                return emptyList()
            }
        val arr = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["rankinglist"] as? JsonArray
        }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { it as? JsonObject }.mapNotNull { it.toChannelHit() }.take(limit)
    }

    /** 电台地区/网络台：`GET .../api/mobile/radio/filter` → {regionsRes:[{id:407,title:"网络台"},{id:3,title:"北京"}…]} */
    suspend fun radioRegions(): List<Pair<String, String>> {
        val body = runCatching { get("https://webapi.qingting.fm/api/mobile/radio/filter") }
            .getOrElse { return emptyList() }
        val arr = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["regionsRes"] as? JsonArray
        }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val rid = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = o["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            title to rid
        }
    }

    /**
     * 某个地区/网络台的电台列表：`GET .../api/mobile/radiopage/list/<regionId>`
     * → {radioList:[{content_id:339, content_type:"channel", cover, title, description}]}，一次 10 个（实测无分页参数）。
     */
    suspend fun radioByRegion(regionId: String): List<AlbumHit> {
        val body = runCatching {
            get("https://webapi.qingting.fm/api/mobile/radiopage/list/$regionId")
        }.getOrElse {
            YLog.w("qingting", "电台列表拉取失败 $regionId: ${it.message}")
            return emptyList()
        }
        val arr = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["radioList"] as? JsonArray
        }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val rid = o["content_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            AlbumHit(
                id = rid,
                name = title,
                coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull,
                artist = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                sourceId = "qingting",
                kind = "radio",
            )
        }
    }

    /** 分类内容的一条：`link.content` 是频道 id，`free:false` 是会员专辑 */
    private fun JsonObject.toCatChannel(): AlbumHit? {
        val ch = ((this["link"] as? JsonObject)?.get("content")?.jsonPrimitive?.contentOrNull)
            ?: return null
        val title = this["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isBlank()) return null
        val plays = this["playCnt"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val cnt = this["programCnt"]?.jsonPrimitive?.longOrNull ?: 0L
        return AlbumHit(
            id = ch,
            name = title,
            coverUrl = this["imgUrl"]?.jsonPrimitive?.contentOrNull,
            artist = listOf(plays, if (cnt > 0) "$cnt 集" else "").filter { it.isNotBlank() }.joinToString(" · "),
            size = cnt,
            sourceId = "qingting",
            kind = "audiobook",
            paid = this["free"]?.jsonPrimitive?.booleanOrNull == false,
        )
    }

    /** 榜单/首页的一条：频道 id 要从 `urlScheme`（`/vchannels/<id>`）里抠 */
    private fun JsonObject.toChannelHit(): AlbumHit? {
        val scheme = this["urlScheme"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val chId = scheme.substringAfter("/vchannels/", "").substringBefore('/').ifBlank {
            scheme.substringAfter("/channels/", "").substringBefore('/')
        }
        if (chId.isBlank()) return null
        val title = this["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isBlank()) return null
        val plays = this["playCount"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val count = this["programCount"]?.jsonPrimitive?.longOrNull ?: 0L
        return AlbumHit(
            id = chId,
            name = title,
            coverUrl = this["imgUrl"]?.jsonPrimitive?.contentOrNull,
            artist = listOf(plays, if (count > 0) "$count 集" else "").filter { it.isNotBlank() }.joinToString(" · "),
            size = count,
            sourceId = "qingting",
            kind = "audiobook",
            paid = this["free"]?.jsonPrimitive?.booleanOrNull == false,
        )
    }
}
