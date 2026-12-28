package com.yanchi.music.data.source.douyu

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LiveSource
import com.yanchi.music.data.source.LiveState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 斗鱼直播。**只接到「看得到、点得进去」，取流没接通，这一条如实写在下面。**
 *
 * 2026-12-28 实测：
 *
 * 1. 列表 `www.douyu.com/japi/weblist/apinc/allpage/6/<页码>`
 *    —— 裸 GET `error=0`，列表在 `data.rl`，**一页 40 条**。字段 `rid` 房间号 / `rn` 标题 /
 *    `nn` 主播 / `av` 头像 / `rs16` 封面 / `ol` 热度 / `c2name` 二级分类。
 *    第一段路径是分类 id，这里固定用 `6`（实测返回全站热门池），**它的确切语义没有文档可对，
 *    所以只当「推荐」用，不当分区**——别把它写进 [areas]。
 *
 * 2. 取流 **接不通**：`lapi/live/getH5Play/<房间号>` 缺 `v` 参数一律回
 *    `{"error":-9,"msg":"时间戳错误"}`；`v` 要由 `swf_api/homeH5Enc?rids=` 返回的那段
 *    JS（`var vdwdae325w_64we=...; function reXXXX(){...}`）现算，属页面自算签名。
 *    按既定规矩不在 Kotlin 里复刻，也不在这里假装接通 —— [play] 留默认 null，
 *    界面回落站方网页，行为与现在 B 站那版一致。
 *    `betard/<房间号>` 只给元信息（`room_name` / `nickname` / `second_lvl_name`），
 *    `video_url` 是 null，拿不到直链，别改用它。
 *
 * 3. 分区树（**2026-12-28 实测过 4 条路，都不通，留空不是偷懒**）：
 *    - `japi/weblist/apinc/allpage/<cate>/<n>` 的 `cate=1..6` **不是分区维度**：
 *      cate=1 里是王者荣耀/热门游戏/和平精英混排，cate=6 里是 CS2/王者荣耀/英雄联盟混排；
 *      追加 `?cate_id=1` 也无效。`allpagebycategory` / `cateRoom` / `getCateList` / `japi/nav/getCatList` 全 404。
 *    - `directory/columnRoom/{djry|PCgame|syxx|znl}` 四个一级页都 200，但页面里抓到的 `/g_xxx`
 *      四页**完全一样**（那是顶部热门游戏导航），不是该分类下的二级列表。
 *    - 唯一有数据的是 `g_<short>` 单游戏页（如 `g_LOL`），SSR 里内嵌 40 个房间对象，
 *      但页面里没有任何 `/japi`、`/wgapi`、`/lapi` 可抄的接口路径，也搜不到 `__NUXT__`/`__INITIAL_STATE__`。
 *      走它就得在 Kotlin 里解析一大坨页面内嵌 JSON，站方一改版就全废 —— 这条明确不做。
 *    所以斗鱼现在只能在「推荐」里出，界面上跟用户说清楚（见 LiveHub.areaOwners）。
 *
 * 4. 搜索：`japi/search/api/getSearchRec` 只回联想词，`searchShow` 回 `error=9 搜索过于频繁`，留默认空实现。
 */
class DouyuLiveSource : LiveSource {

    override val id = "douyu"
    override val liveName = "斗鱼直播"

    /** 斗鱼取流没接通（缺 `v` 签名），这个网页地址是它现在唯一的播法 */
    override fun webUrl(roomId: String): String = "https://www.douyu.com/$roomId"

    /** 斗鱼列表接口一页固定 40 条 */
    private companion object {
        const val PER_PAGE = 40
        const val POOL = 6
        const val MEMO_MS = 120_000L
    }

    private val pageMemo = HashMap<Int, Pair<Long, List<LiveRoom>>>()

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

    private suspend fun loadPage(apiPage: Int): List<LiveRoom> {
        val now = System.currentTimeMillis()
        pageMemo[apiPage]?.let { (at, rooms) -> if (now - at < MEMO_MS) return rooms }
        val url = "https://www.douyu.com/japi/weblist/apinc/allpage/$POOL/$apiPage"
        val body = runCatching {
            Http.call(
                url,
                mapOf(
                    "User-Agent" to Http.UA,
                    "Referer" to "https://www.douyu.com/directory/all",
                    "Accept" to "application/json, text/plain, */*",
                ),
            ) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(id, "列表失败 page=$apiPage ${e.javaClass.simpleName} ${e.message}")
            return emptyList()
        }
        val root = runCatching {
            com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
        }.getOrElse { e ->
            YLog.w(id, "列表解析失败 page=$apiPage ${e.message}")
            return emptyList()
        }
        val err = root["error"]?.jsonPrimitive?.intOrNull ?: -1
        if (err != 0) {
            YLog.w(id, "列表 error=$err page=$apiPage msg=${root["msg"]?.jsonPrimitive?.contentOrNull}")
            return emptyList()
        }
        val data = root["data"] as? JsonObject ?: return emptyList()
        val arr = data["rl"] as? JsonArray ?: return emptyList()
        val rooms = arr.mapNotNull { parseRoom(it as? JsonObject ?: return@mapNotNull null) }
        pageMemo[apiPage] = now to rooms
        YLog.i(id, "列表接口页 $apiPage -> ${rooms.size} 条（pgcnt ${data["pgcnt"]?.jsonPrimitive?.intOrNull}）")
        return rooms
    }

    /**
     * 房间状态：`betard/<房间号>` 的 `room.show_status` 实测 1=在播、0=未开播、2=轮播，
     * `show_time` 是开播时间（秒）。betard 没有可靠的人气字段（实测无 ol/online/hot），
     * online 留 0，界面不会拿 0 覆盖已有数字。其它状态值当作查不到（null）。
     */
    override suspend fun state(roomId: String): LiveState? {
        if (roomId.isBlank()) return null
        val url = "https://www.douyu.com/betard/$roomId"
        val root = runCatching {
            val body = Http.call(
                url,
                mapOf(
                    "User-Agent" to Http.UA,
                    "Referer" to "https://www.douyu.com/$roomId",
                    "Accept" to "application/json, text/plain, */*",
                ),
            ) { it.body?.string().orEmpty() }
            com.yanchi.music.core.json.AppJson.parseToJsonElement(body).jsonObject
        }.getOrElse { e ->
            YLog.w(id, "开播状态失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val room = root["room"] as? JsonObject ?: return null
        val st = parseBetardState(room)
        return if (st.liveStatus.isBlank() && st.online <= 0L) null else st
    }

    /** `betard` 的 `room` 对象 → [LiveState] */
    internal fun parseBetardState(room: JsonObject): LiveState {
        val status = when (room["show_status"]?.jsonPrimitive?.intOrNull) {
            1 -> LiveRoom.STATUS_ON
            0 -> LiveRoom.STATUS_OFF
            2 -> LiveRoom.STATUS_ROUND
            else -> ""
        }
        val startSec = room["show_time"]?.jsonPrimitive?.longOrNull ?: 0L
        val started = if (status == LiveRoom.STATUS_ON && startSec > 0L) startSec * 1000L else 0L
        return LiveState(liveStatus = status, startedAt = started, online = 0L)
    }

    /** `data.rl` 一条：`rid` / `rn` / `nn` / `av` / `rs16` / `ol` / `c2name` */
    private fun parseRoom(o: JsonObject): LiveRoom? {
        val rid = o["rid"]?.jsonPrimitive?.longOrNull ?: return null
        if (rid <= 0L) return null
        val title = o["rn"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val cover = o["rs16"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (title.isBlank() && cover.isBlank()) return null
        return LiveRoom(
            id = rid.toString(),
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = title,
            anchor = o["nn"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            avatar = o["av"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cover = cover,
            online = o["ol"]?.jsonPrimitive?.longOrNull ?: 0L,
            area = o["c2name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            sourceId = id,
        )
    }
}
