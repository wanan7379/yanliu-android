package com.yanchi.music.data.source.huya

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LivePlay
import com.yanchi.music.data.source.LiveSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 虎牙直播。**2026-12-28 全部用真请求验过，不是抄文档**：
 *
 * 1. 推荐/全站列表 `www.huya.com/cache.php?m=LiveList&do=getLiveListByPage&tagAll=0&page=N`
 *    —— 裸 GET 就 `code=200`，**必须处理 gzip**（OkHttp 自己解，这里不用管）；
 *    列表在 `data.datas`（不是 `data.list`），**一页固定 120 条**，`data.totalPage` = 56。
 *
 * 2. 取流 `mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=<房间号>`
 *    —— `data.liveStatus` 是 `ON`/`OFF`；地址在 `data.stream.hls.multiLine[]`，
 *    每条给 `url` / `cdnType` / `webPriorityRate`。
 *    **线路质量不等于优先值**：实测 TX 50 分、HS 45 分、AL 5 分，但 TX 与 AL 全 403，
 *    只有 HS 回 200 + 真 `#EXTM3U`（http 与 https 都通）。所以按 `webPriorityRate` 降序**逐条探测**，
 *    不能只取第一条。flv 那条 `stream.flv.multiLine[]` 也 200（517 KB），但 media3 不吃，
 *    只在 hls 全废时照实回给界面做回落判断。
 *
 * 3. 分区与搜索：**没接**。`m=LiveList&do=json2` / `do=getCateList` 现在一律回 HTML 首页（接口下线），
 *    `m=Search&do=searchAnchor` 同样回 HTML；`tagAll=<gid>` 也不是分区过滤（1/2/3 返回同一批）。
 *    没有实测支撑就先留空实现 —— 界面不会画分区 chip，也不会假装能搜。
 */
class HuyaLiveSource : LiveSource {

    override val id = "huya"
    override val liveName = "虎牙直播"
    override val nativePlay = true

    override fun webUrl(roomId: String): String = "https://www.huya.com/$roomId"

    /** 接口一页固定 120 条，这里按 size 切片，别把 120 条一次性塞给界面 */
    private companion object {
        const val PER_PAGE = 120
        const val MEMO_MS = 120_000L
    }

    private val pageMemo = HashMap<Int, Pair<Long, List<LiveRoom>>>()

    private suspend fun getJson(url: String, referer: String): JsonObject {
        val body = Http.call(
            url,
            mapOf(
                "User-Agent" to Http.UA,
                "Referer" to referer,
                "Accept" to "application/json, text/plain, */*",
            ),
        ) { it.body?.string().orEmpty() }
        return com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
    }

    override suspend fun recommend(page: Int, size: Int): List<LiveRoom> {
        if (size <= 0) return emptyList()
        val p = page.coerceAtLeast(0)
        val start = p * size
        val apiPage = start / PER_PAGE + 1
        val offset = start % PER_PAGE
        val all = loadPage(apiPage)
        if (all.isEmpty()) return emptyList()
        val from = offset.coerceAtMost(all.size)
        val to = (from + size).coerceAtMost(all.size)
        val slice = all.subList(from, to)
        YLog.i(id, "推荐 p=${p + 1} 接口页 $apiPage 偏移 $offset -> ${slice.size} 条")
        return slice
    }

    /** 拉接口某一页并记住 2 分钟：切 size 时别重复打同一个接口 */
    private suspend fun loadPage(apiPage: Int): List<LiveRoom> {
        val now = System.currentTimeMillis()
        pageMemo[apiPage]?.let { (at, rooms) -> if (now - at < MEMO_MS) return rooms }
        val url = "https://www.huya.com/cache.php?m=LiveList&do=getLiveListByPage" +
            "&tagAll=0&page=$apiPage"
        val root = runCatching { getJson(url, "https://www.huya.com/") }.getOrElse { e ->
            YLog.w(id, "列表失败 page=$apiPage ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val code = root["status"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 200) {
            YLog.w(id, "列表 status=$code page=$apiPage")
            return emptyList()
        }
        val data = root["data"] as? JsonObject ?: return emptyList()
        val arr = data["datas"] as? JsonArray ?: return emptyList()
        val rooms = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        pageMemo[apiPage] = now to rooms
        YLog.i(id, "列表接口页 $apiPage -> ${rooms.size} 条（totalPage ${data["totalPage"]?.jsonPrimitive?.intOrNull}）")
        return rooms
    }

    /**
     * 取流。拿不到 hls 返回 null，界面回落站方网页；**不返回 flv**，
     * 因为 media3 不支持 FLV，返回了只会让界面以为能播然后黑屏。
     */
    override suspend fun play(roomId: String, quality: String): LivePlay? {
        if (roomId.isBlank()) return null
        val url = "https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=$roomId"
        val root = runCatching { getJson(url, "https://www.huya.com/$roomId") }.getOrElse { e ->
            YLog.w(id, "取流失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val data = root["data"] as? JsonObject ?: return null
        val live = data["liveStatus"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (live != "ON") {
            YLog.i(id, "取流跳过 room=$roomId liveStatus=$live（未开播）")
            return null
        }
        val stream = data["stream"] as? JsonObject ?: return null
        val hls = stream["hls"] as? JsonObject ?: return null
        val lines = (hls["multiLine"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .map { o ->
                Triple(
                    o["url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    o["cdnType"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    o["webPriorityRate"]?.jsonPrimitive?.intOrNull ?: 0,
                )
            }
            .filter { it.first.isNotBlank() }
            .sortedByDescending { it.third }

        for ((lineUrl, cdn, rate) in lines) {
            // 域名实测 https 与 http 同结果，统一走 https，少一个明文依赖
            val u = if (lineUrl.startsWith("http://")) "https://" + lineUrl.removePrefix("http://") else lineUrl
            if (probeOk(u)) {
                YLog.i(id, "取流 room=$roomId 线路 $cdn($rate) 通过")
                return LivePlay(url = u, format = "hls", line = "hls-$cdn")
            }
            YLog.i(id, "取流 room=$roomId 线路 $cdn($rate) 不通，试下一条")
        }
        YLog.w(id, "取流 room=$roomId hls 线路全不通（${lines.size} 条）")
        return null
    }

    /** m3u8 只有 1 KB 左右，整段读下来看签名头，不用 Range */
    private suspend fun probeOk(u: String): Boolean = runCatching {
        Http.call(
            u,
            mapOf("User-Agent" to Http.UA, "Referer" to "https://www.huya.com/"),
        ) { resp ->
            resp.isSuccessful && resp.body?.string().orEmpty().let {
                it.startsWith("#EXTM3U") || it.contains("#EXTM3U")
            }
        }
    }.getOrDefault(false)

    /**
     * `data.datas` 一条的结构（2026-12-28 实测字段）：
     * `profileRoom` 房间号、`nick` 主播名、`avatar180` 头像、`screenshot` 封面、
     * `roomName` 常常是空串要用 `introduction`、`totalCount` 人气、`gameFullName` 分区名。
     */
    private fun parseRoom(o: JsonObject): LiveRoom? {
        val roomId = o["profileRoom"]?.jsonPrimitive?.longOrNull ?: return null
        if (roomId <= 0L) return null
        val title = o["roomName"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank {
            o["introduction"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
        val cover = o["screenshot"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (title.isBlank() && cover.isBlank()) return null
        return LiveRoom(
            id = roomId.toString(),
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = title,
            anchor = o["nick"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            avatar = o["avatar180"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cover = cover,
            // 虎牙的 totalCount 是「人气」，口径和 B 站 online 不同，只用来排序和展示
            online = o["totalCount"]?.jsonPrimitive?.longOrNull ?: 0L,
            area = o["gameFullName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            sourceId = id,
        )
    }
}
