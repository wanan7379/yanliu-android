package com.yanchi.music.data.source.douyin

import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveRoom

/**
 * 抖音分区页（`live.douyin.com/categorynew/4_10x`）的解析。
 *
 * **为什么解析 HTML 而不是接口**（2026-12-30 真机取证定的）：`/webcast/web/partition/detail/header/`
 * 不管是我们的请求、还是页面**自己**发的请求，回的都是
 * `{"message":"Request params error"} status_code:10011` —— hook 把页面自己那条 fetch 的响应也截下来了，
 * 一模一样。试过 `partition=103` / `partition=4_103` / `partition_id=103` / 只带 `partition_type`
 * 四种写法，全是 10011（期间登录态已确认有效，`/webcast/user/me/` 回的是真实用户）。
 * 也就是说这个接口在 web 端已经不通了，不是我们参数拼错。
 *
 * 而分区页 SSR 里的数据是全的：
 * - 一级：`categoryData` 里 `{"partition":{"id_str":"103","type":4,"title":"游戏"}}`，8 个
 *   （聊天 101 / 音乐 102 / 游戏 103 / 二次元 104 / 舞蹈 105 / 文化 106 / 生活 107 / 运动 108）；
 * - 房间：`roomsData` 里 `{"count":15,"offset":15,"data":[{"room":{…}}]}`，一页 15 个，
 *   每个 room 带 `web_rid` / `title` / `cover.url_list` / `room_view_stats.display_value` / `owner.nickname`。
 *
 * 这段 JSON 在 HTML 里是**被转义成字符串**藏在 `self.__pace_f.push([1,"…"])` 里的
 * （`\"` 与 `\u0026` 两种转义），所以先局部反转义再按 `"room":{"id_str":"` 切块。
 * **不整体 `JSON.parse`**：payload 里有 `"episode_extra":"$undefined"` 这种非 JSON 值，
 * 整体解析必失败（宿主机试过，报 `Expecting ',' delimiter`）。
 *
 * 二级分区拿不到：`categoryData` 里每个一级的 `sub_partition` 是**固定壳** ——
 * 抓 `4_101`（聊天）/`4_102`（音乐）/`4_104`（二次元）/`4_108`（运动）四个页面，
 * 返回的二级都是同一批游戏分类（三角洲行动/王者荣耀/和平精英…），不是各区自己的。
 * 所以只做一级，二级留空，界面上不会画出错的 chip。
 */
internal object DouyinCategory {

    const val BASE = "https://live.douyin.com"

    /** 站内 id 是 `103`，页面路径上多一个 `4_` 前缀（`/categorynew/4_103`） */
    fun pathOf(topId: String): String = if (topId.startsWith("4_")) topId else "4_$topId"

    fun pageUrl(topId: String): String = "$BASE/categorynew/${pathOf(topId)}"

    private const val CAT_AT = "\"categoryData\""
    private const val ROOMS_AT = "\"roomsData\""

    /** 一级：`{"partition":{"id_str":"103","type":4,"title":"游戏"` —— 只要 `type:4` 的那层 */
    private val TOP = Regex("\"partition\":\\{\"id_str\":\"(\\d+)\",\"type\":4,\"title\":\"([^\"]+)\"")

    /** 一个房间块的起点；块与块之间是一整个 room 对象 */
    private val BLOCK = Regex("\"room\":\\{\"id_str\":\"")
    private val RID = Regex("\"web_rid\":\"(\\d+)\"")
    private val TITLE = Regex("\"title\":\"([^\"]*)\"")
    private val COVER = Regex("\"cover\":\\{\"url_list\":\\[\"([^\"]+)\"")
    private val ONLINE = Regex("\"room_view_stats\":\\{[^}]*?\"display_value\":(\\d+)")
    private val NICK = Regex("\"owner\":\\{\"nickname\":\"([^\"]*)\"")
    private val OWNER_ID = Regex("\"owner\":\\{\"nickname\":\"[^\"]*\",\"id_str\":\"(\\d+)\"")

    /**
     * 一级分区树。解析不出来（页面改版 / 拿到的是壳页）就回空 —— 界面不会画那排 chip，
     * 只走推荐 + 搜索，不会出现一排点不开的假分区。
     */
    fun tops(html: String): List<LiveArea> {
        val all = decode(html)
        val at = all.indexOf(CAT_AT)
        if (at < 0) return emptyList()
        val zone = all.substring(at, minOf(all.length, at + 60_000))
        return TOP.findAll(zone).map { m ->
            LiveArea(
                id = pathOf(m.groupValues[1]),
                name = m.groupValues[2],
                sourceId = DouyinSource.ID,
            )
        }.distinctBy { it.id }.toList()
    }

    /**
     * 分区首屏房间（页面只给这一页，15 条）。`page > 0` 由调用方拦掉 ——
     * 翻页接口 `more_live` 的参数还没摸对（带 `partition/partition_type/offset/count` 回
     * `{"data":{"room":[]},"status_code":0}`：签名没问题，是参数不对）。
     */
    fun rooms(html: String, sourceId: String): List<LiveRoom> {
        val all = decode(html)
        val at = all.indexOf(ROOMS_AT)
        if (at < 0) return emptyList()
        val zone = all.substring(at, minOf(all.length, at + 600_000))
        val starts = BLOCK.findAll(zone).map { it.range.first }.toList()
        if (starts.isEmpty()) return emptyList()
        val out = ArrayList<LiveRoom>(starts.size)
        starts.forEachIndexed { i, from ->
            val to = if (i + 1 < starts.size) starts[i + 1] else minOf(zone.length, from + 20_000)
            val blk = zone.substring(from, to)
            val rid = RID.find(blk)?.groupValues?.get(1) ?: return@forEachIndexed
            out.add(
                LiveRoom(
                    id = rid,
                    uid = OWNER_ID.find(blk)?.groupValues?.get(1)?.toLongOrNull() ?: 0L,
                    title = TITLE.find(blk)?.groupValues?.get(1).orEmpty(),
                    anchor = NICK.find(blk)?.groupValues?.get(1).orEmpty(),
                    cover = COVER.find(blk)?.groupValues?.get(1).orEmpty(),
                    online = ONLINE.find(blk)?.groupValues?.get(1)?.toLongOrNull() ?: 0L,
                    // 分区页里没有可靠的分区名（二级是固定壳），照实留空，不编
                    area = "",
                    sourceId = sourceId,
                    // 分区页只列在播房，状态留空 = 「源没给」，不当未开播
                    liveStatus = "",
                    startedAt = 0L,
                ),
            )
        }
        return out
    }

    /**
     * `\"` → `"`、`\u0026` → `&`（封面 URL 的 query 分隔符就是它）。
     *
     * **必须先整页 decode 再找锚点**：转义态里键名长这样 `\"categoryData\"` ——
     * 最后一个字符是反斜杠，`"categoryData"` 这个子串**在转义态里根本不存在**
     * （踩过：先 indexOf 再 decode，解析恒为空，单测直接抓出来了）。
     */
    private fun decode(html: String): String =
        html.replace("\\\"", "\"").replace("\\u0026", "&")
}
