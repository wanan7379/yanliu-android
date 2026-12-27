package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LiveSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * B 站直播。只做两件事：推荐流一页、按词搜一页。
 *
 * **两个接口都是 2026-12-27 用真请求逐条验过的**（不是抄文档）：
 *
 * 1. 推荐流 `room/v1/room/get_user_recommend?page=&page_size=`
 *    —— 必须带 `buvid3` + `buvid4` 的 Cookie，不带直接 `-352`（风控校验失败）；
 *    带了就 `code=0` + 30 条，字段有 `roomid/uid/uname/face/user_cover/system_cover/online/areaName/watched_show`。
 *    第一版试的 `x/web-interface/wbi/index/top/feed/rcmd` 是 **404**（那条路径已经不在了）。
 *
 * 2. 搜索 `x/web-interface/search/type?search_type=live&keyword=&page=`
 *    —— `data.result` 是个**对象**（不是数组），里面 `live_room` 才是列表；
 *    直接按数组读会炸（`KeyError: slice`）。`cate_name` 带 `<em class="keyword">` 高亮标签，要剥。
 *
 * 不继承 `HttpSource`：那个基类是给音乐源用的（它本身就是 `MusicSource`），
 * 直播源往里塞会变成「能往热歌池交歌」。这里直接走 `Http.call`。
 */
class BilibiliLiveSource : LiveSource {

    override val id = "bilibili"
    override val liveName = "B站直播"

    private val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** 拿 buvid3/4 拼 Cookie：直播接口和空间接口一样，认这个不认自己编的 UUID */
    private suspend fun cookieOrNull(): String? {
        val fp = runCatching { Buvid.finger(mapOf("User-Agent" to ua, "Referer" to "https://www.bilibili.com/")) }
            .getOrNull() ?: return null
        return "buvid3=${fp.first}; buvid4=${fp.second}; b_nut=${System.currentTimeMillis() / 1000}"
    }

    private suspend fun getJson(url: String, referer: String): JsonObject {
        val ck = cookieOrNull()
        val headers = buildMap {
            put("User-Agent", ua)
            put("Referer", referer)
            put("Origin", "https://live.bilibili.com")
            put("Accept", "application/json, text/plain, */*")
            if (ck != null) put("Cookie", ck)
        }
        val body = Http.call(url, headers) { it.body?.string().orEmpty() }
        return com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
    }

    override suspend fun recommend(page: Int, size: Int): List<LiveRoom> {
        val p = page.coerceAtLeast(0)
        val url = "https://api.live.bilibili.com/room/v1/room/get_user_recommend" +
            "?page=${p + 1}&page_size=${size.coerceIn(1, 30)}"
        val root = runCatching { getJson(url, "https://live.bilibili.com/") }.getOrElse { e ->
            YLog.w(id, "直播推荐失败 p=${p + 1} ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            YLog.w(id, "直播推荐 code=$code msg=${root["message"]?.jsonPrimitive?.contentOrNull}")
            return emptyList()
        }
        val arr: JsonArray = root["data"]?.let { if (it is JsonArray) it else null } ?: return emptyList()
        val list = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        YLog.i(id, "直播推荐 p=${p + 1} -> ${list.size} 条")
        return list
    }

    override suspend fun search(keyword: String, page: Int, size: Int): List<LiveRoom> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList()
        val p = page.coerceAtLeast(0)
        val url = "https://api.bilibili.com/x/web-interface/search/type" +
            "?search_type=live&keyword=${enc(kw)}&page=${p + 1}"
        val root = runCatching { getJson(url, "https://search.bilibili.com/") }.getOrElse { e ->
            YLog.w(id, "直播搜索失败 kw=$kw ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            YLog.w(id, "直播搜索 code=$code msg=${root["message"]?.jsonPrimitive?.contentOrNull}")
            return emptyList()
        }
        // data.result 是对象：{live_room:[...], live_user:[...]}。按数组读会炸。
        val result = root["data"]?.jsonObject?.get("result")
        val rooms = when (result) {
            is JsonArray -> result
            is JsonObject -> result["live_room"] as? JsonArray
            else -> null
        } ?: return emptyList()
        val list = rooms.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            parseRoom(o, searchMode = true)
        }
        YLog.i(id, "直播搜索 kw=$kw p=${p + 1} -> ${list.size} 条")
        return list
    }

    /**
     * 分区树 + 按分区要房间。**2026-12-28 真打验过**：
     *
     * - 分区树 `room/v1/Area/getList?show_pinyin=1`：无签名、无 Cookie，`code=0`，
     *   返回 网游(118 子) / 手游(205) / 单机(91) / 娱乐(5) / 电台(3) / 虚拟主播(7) / 聊天室(3) / 生活(11)。
     * - 分区房间 `room/v3/area/getRoomList?platform=web&parent_area_id=&area_id=&sort_type=online&page=&page_size=`：
     *   **连 buvid 都不用**，裸 GET 就 `code=0` + 30 条（`data.count` 是总数）。
     *   之前走的 `xlive/web-interface/v1/second/getList` 回 -352，不是缺身份，是**接口本身要 wbi**，
     *   而这条 v3 老接口不要；替它是自找麻烦。
     */
    override suspend fun areas(): List<LiveArea> {
        val url = "https://api.live.bilibili.com/room/v1/Area/getList?show_pinyin=1"
        val root = runCatching { getJson(url, "https://live.bilibili.com/") }.getOrElse { e ->
            YLog.w(id, "直播分区树失败 ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            YLog.w(id, "直播分区树 code=$code")
            return emptyList()
        }
        val arr = root["data"] as? JsonArray ?: return emptyList()
        val out = ArrayList<LiveArea>()
        for (el in arr) {
            val p = el as? JsonObject ?: continue
            val pid = p["id"]?.jsonPrimitive?.intOrNull?.toString() ?: continue
            val pname = p["name"].str()
            if (pname.isBlank()) continue
            out += LiveArea(id = pid, name = pname, sourceId = id)
            (p["list"] as? JsonArray)?.forEach { c ->
                val o = c as? JsonObject ?: return@forEach
                val cid = o["id"]?.jsonPrimitive?.intOrNull?.toString() ?: return@forEach
                val cname = (o["name"] ?: o["subName"]).str()
                if (cname.isNotBlank()) {
                    out += LiveArea(id = cid, name = cname, parentId = pid, parentName = pname, sourceId = id)
                }
            }
        }
        YLog.i(id, "直播分区树 ${out.count { it.isChild }} 个二级 / ${out.count { !it.isChild }} 个一级")
        return out
    }

    override suspend fun areaRooms(parentId: String, areaId: String, page: Int, size: Int): List<LiveRoom> {
        if (parentId.isBlank()) return emptyList()
        val p = page.coerceAtLeast(0)
        val url = "https://api.live.bilibili.com/room/v3/area/getRoomList" +
            "?platform=web&parent_area_id=$parentId&area_id=${areaId.ifBlank { "0" }}" +
            "&sort_type=online&page=${p + 1}&page_size=${size.coerceIn(1, 30)}"
        val root = runCatching { getJson(url, "https://live.bilibili.com/") }.getOrElse { e ->
            YLog.w(id, "分区房间失败 parent=$parentId area=$areaId ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) {
            YLog.w(id, "分区房间 code=$code parent=$parentId area=$areaId")
            return emptyList()
        }
        val data = root["data"] as? JsonObject ?: return emptyList()
        val arr = data["list"] as? JsonArray ?: return emptyList()
        val list = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        YLog.i(id, "分区房间 parent=$parentId area=$areaId p=${p + 1} -> ${list.size} 条")
        return list
    }

    /**
     * 推荐流与搜索的字段名不完全一样，这里一次收齐：
     * 头像 `face`(推荐) / `uface`(搜索)；封面 `user_cover`(推荐) / `cover`(搜索)；
     * 分区 `areaName`(推荐) / `cate_name`(搜索，带高亮标签)。
     */
    private fun parseRoom(o: JsonObject, searchMode: Boolean = false): LiveRoom? {
        val roomId = o["roomid"]?.jsonPrimitive?.longOrNull ?: return null
        if (roomId <= 0L) return null
        val cover = (o["user_cover"] ?: o["cover"]).str().fixUrl()
        val systemCover = o["system_cover"].str().fixUrl()
        val watched = o["watched_show"]?.let { it as? JsonObject }
            ?.get("num")?.jsonPrimitive?.longOrNull ?: 0L
        return LiveRoom(
            id = roomId.toString(),
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = o["title"].str().stripTags(),
            anchor = o["uname"].str().stripTags(),
            avatar = (o["face"] ?: o["uface"]).str().fixUrl(),
            cover = cover.ifBlank { systemCover },
            online = o["online"]?.jsonPrimitive?.longOrNull ?: 0L,
            watched = watched,
            area = (o["areaName"] ?: o["cate_name"]).str().stripTags(),
            sourceId = id,
        ).takeIf { it.title.isNotBlank() || it.cover.isNotBlank() }
    }

    private fun kotlinx.serialization.json.JsonElement?.str(): String =
        this?.jsonPrimitive?.contentOrNull.orEmpty()

    /** `//i0.hdslb.com/...` → `https://i0.hdslb.com/...` */
    private fun String.fixUrl(): String = when {
        startsWith("//") -> "https:$this"
        startsWith("http") -> this
        isBlank() -> ""
        else -> this
    }

    /** 搜索里的 `cate_name` 长这样：`<em class="keyword">英雄</em>联盟` */
    private fun String.stripTags(): String = replace(Regex("<[^>]+>"), "").trim()

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
}
