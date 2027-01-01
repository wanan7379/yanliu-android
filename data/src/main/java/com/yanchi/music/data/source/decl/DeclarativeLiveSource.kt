package com.yanchi.music.data.source.decl

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.DanmakuSendResult
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LiveEmoticon
import com.yanchi.music.data.model.LivePlay
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveSecond
import com.yanchi.music.data.model.LiveState
import com.yanchi.music.data.source.LiveSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * 用一份 [LiveConfig] 跑起来的直播源。
 *
 * 覆盖范围就是 [LiveConfig] 说的那四段：推荐流、搜索、分区树、分区房间。
 * 其余能力（取流 / 弹幕 / 关注 / 批量状态）**原样转给同 id 的手写源** [base] ——
 * 注册表是按 id 整份替换的（`SourceRegistry.liveSources[id] = source`），没有这层转发，
 * 一份只写了列表的配置就会把虎牙的取流、斗鱼的弹幕一起顶掉，直播间变成只能开网页。
 *
 * 和手写直播源的关系与音乐源一致：`SourceList` 里**先注册手写的、后注册配置的**，
 * 同 id 时配置接管它写了的那几段，**没写的段也转给手写源**（不是清空）——
 * 所以配置是「覆盖层」，不是「整份替换」。`base` 为 null（没有同 id 手写源）时，
 * 没写的段才走 [LiveSource] 的默认空实现，界面走它本来就要走的兜底路径。
 */
class DeclarativeLiveSource(
    private val cfg: LiveConfig,
    private val base: LiveSource? = null,
) : LiveSource {

    override val id = cfg.id
    override val liveName = cfg.liveName
    override val nativePlay: Boolean = base?.nativePlay ?: cfg.nativePlay
    override val searchable: Boolean =
        if (cfg.search != null) cfg.searchable else base?.searchable == true
    override val hasAreas: Boolean =
        if (cfg.areas.isNotEmpty()) cfg.hasAreas else base?.hasAreas == true
    override val areaSorts: List<String> =
        cfg.areaSorts.takeIf { it.isNotEmpty() } ?: base?.areaSorts.orEmpty()

    private val log: String get() = "decl/$id"

    /** 直播这几段都不加密、不要引导 Cookie，请求层只用来做「URL 拼装 + 字段规则」 */
    private val net = DeclNet(id, null, null, { null }, { emptyMap() })

    /** 卡片第二个数字的口径由源声明，界面按它换图标 */
    private val secondKind: LiveSecond = runCatching { LiveSecond.valueOf(cfg.secondKind) }
        .getOrDefault(LiveSecond.NONE)

    override fun webUrl(roomId: String): String {
        base?.webUrl(roomId)?.takeIf { it.isNotBlank() }?.let { return it }
        return cfg.webUrl.takeIf { it.isNotBlank() }
            ?.let { DeclText.fill(it, mapOf("roomId" to roomId, "id" to roomId), id) }
            ?: ""
    }

    // ---------------- 取数 ----------------

    private fun ctx(
        keyword: String = "",
        page: Int = 0,
        size: Int = 30,
        parentId: String = "",
        areaId: String = "",
        sort: String = "",
    ): Map<String, String> = mapOf(
        "keyword" to keyword,
        "page" to page.toString(),
        "page1" to (page + 1).toString(),
        "size" to size.toString(),
        "offset" to (page * size).toString(),
        "parentId" to parentId,
        "areaId" to areaId,
        "sort" to sort,
    )

    /** 发一次并切成行；任何失败都只回空——直播列表挂掉不该让整页报错 */
    private suspend fun rows(q: LiveQuery, ctx: Map<String, String>): List<DeclText.Row> {
        // 参数前置条件：一级分区下选「全部」这类「没有对应接口」的情况在这里挡住
        q.requireParams.forEach { k ->
            if (ctx[k].isNullOrBlank()) {
                YLog.i(log, "$id 缺少必需参数 $k，这次不发请求")
                return emptyList()
            }
        }
        return rowsOf(q.query, ctx)
    }

    private suspend fun rowsOf(s: SearchConfig, ctx: Map<String, String>): List<DeclText.Row> =
        withContext(Dispatchers.IO) {
            runCatching { net.fetchWithRetry(s, ctx) }.getOrElse { e ->
                YLog.w(log, "$id 取数失败（${s.url}）：${e.message}")
                return@withContext emptyList()
            }.let { body -> DeclText.rowsIn(body, s, id) }
        }

    /**
     * 行 → [LiveRoom]。`id` 取不到就丢；标题和封面都空也丢——
     * 那种行画在界面上就是一块空白，不如不出现（手写实现也是这条口径）。
     */
    private fun roomsOf(q: LiveQuery, rows: List<DeclText.Row>): List<LiveRoom> {
        val s = q.query
        val kept = DeclText.filterRows(rows, s, id)
        return kept.mapNotNull { row ->
            val rid = DeclText.fieldOf(row, s, "id", id) ?: return@mapNotNull null
            val title = DeclText.fieldOf(row, s, "title", id).orEmpty()
            val cover = DeclText.fieldOf(row, s, "cover", id).orEmpty()
            if (title.isBlank() && cover.isBlank()) return@mapNotNull null
            LiveRoom(
                id = rid,
                uid = DeclText.fieldOf(row, s, "uid", id)?.toLongOrNull() ?: 0L,
                title = title,
                anchor = DeclText.fieldOf(row, s, "anchor", id).orEmpty(),
                avatar = DeclText.fieldOf(row, s, "avatar", id).orEmpty(),
                cover = cover,
                online = DeclText.fieldOf(row, s, "online", id)?.toLongOrNull() ?: 0L,
                second = DeclText.fieldOf(row, s, "second", id)?.toLongOrNull() ?: 0L,
                secondKind = secondKind,
                area = DeclText.fieldOf(row, s, "area", id).orEmpty(),
                sourceId = id,
                liveStatus = DeclText.fieldOf(row, s, "liveStatus", id).orEmpty(),
            )
        }.distinctBy { it.id }
    }

    private fun take(rooms: List<LiveRoom>, size: Int) =
        if (size > 0) rooms.take(size) else rooms

    // ---------------- LiveSource ----------------

    override suspend fun recommend(page: Int, size: Int): List<LiveRoom> {
        val q = cfg.recommend ?: return base?.recommend(page, size).orEmpty()
        val got = roomsOf(q, rows(q, ctx(page = page, size = size)))
        YLog.i(log, "$id 推荐 p=${page + 1} -> ${got.size} 个直播间（配置）")
        return take(got, size)
    }

    override suspend fun search(keyword: String, page: Int, size: Int): List<LiveRoom> {
        val q = cfg.search ?: return base?.search(keyword, page, size).orEmpty()
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList()
        val got = roomsOf(q, rows(q, ctx(keyword = kw, page = page, size = size)))
        YLog.i(log, "$id 搜「$kw」p=${page + 1} -> ${got.size} 个直播间（配置）")
        return take(got, size)
    }

    /**
     * 分区树：一页一个请求，页面上的条目挂在 `page.id` 下。
     *
     * 一级名字由配置写死——虎牙那四个分类页的 `<title>` 全退化成同一句话，
     * 页面上根本读不出一级叫什么。
     */
    override suspend fun areas(): List<LiveArea> {
        if (cfg.areas.isEmpty()) return base?.areas().orEmpty()
        if (!hasAreas) return emptyList()
        val out = ArrayList<LiveArea>()
        for (p in cfg.areas) {
            val rows = rowsOf(p.query, ctx())
            val kids = rows.mapNotNull { row ->
                val cid = DeclText.fieldOf(row, p.query, "id", id) ?: return@mapNotNull null
                val cname = DeclText.fieldOf(row, p.query, "title", id) ?: return@mapNotNull null
                cid to cname
            }.distinctBy { it.first }
            if (kids.isEmpty()) {
                YLog.w(log, "$id 分区页 ${p.id} 没解析到二级（页面结构可能变了）")
                continue
            }
            out += LiveArea(id = p.id, name = p.name, sourceId = id, group = p.group)
            kids.forEach { (cid, cname) ->
                out += LiveArea(
                    id = cid,
                    name = cname,
                    parentId = p.id,
                    parentName = p.name,
                    sourceId = id,
                    group = p.group,
                )
            }
            YLog.i(log, "$id 分区页 ${p.id} -> ${kids.size} 个二级")
        }
        return out
    }

    override suspend fun areaRooms(
        parentId: String,
        areaId: String,
        page: Int,
        size: Int,
        sort: String,
    ): List<LiveRoom> {
        val q = cfg.areaRooms
            ?: return base?.areaRooms(parentId, areaId, page, size, sort).orEmpty()
        val got = roomsOf(
            q,
            rows(q, ctx(page = page, size = size, parentId = parentId, areaId = areaId, sort = sort)),
        )
        YLog.i(log, "$id 分区 $parentId/$areaId p=${page + 1} -> ${got.size} 个直播间（配置）")
        return take(got, size)
    }

    // ---------------- 配置管不着的那几项：原样转给同 id 的手写源 ----------------
    //
    // 转发的意义在注册表：`SourceRegistry.registerLive` 是按 id **整份替换**，
    // 配置只写了列表时，这些能力若不转发就等于被删掉了。

    override suspend fun play(roomId: String, quality: String): LivePlay? =
        base?.play(roomId, quality)

    override fun danmakuFlow(roomId: String): Flow<LiveDanmaku>? = base?.danmakuFlow(roomId)

    override val danmakuSendable: Boolean get() = base?.danmakuSendable ?: false

    override val danmakuMaxLen: Int get() = base?.danmakuMaxLen ?: 100

    override suspend fun sendDanmaku(roomId: String, text: String): DanmakuSendResult =
        base?.sendDanmaku(roomId, text) ?: DanmakuSendResult.Unsupported

    override suspend fun emoticons(roomId: String): List<LiveEmoticon> = base?.emoticons(roomId).orEmpty()

    override suspend fun followed(): List<LiveRoom> = base?.followed().orEmpty()

    override suspend fun setFollow(roomId: String, on: Boolean): Boolean =
        base?.setFollow(roomId, on) ?: false

    override suspend fun state(roomId: String): LiveState? = base?.state(roomId)

    override suspend fun isLive(roomId: String): Boolean? = base?.isLive(roomId)

    override suspend fun states(roomIds: List<String>): Map<String, LiveState> =
        base?.states(roomIds).orEmpty()
}
