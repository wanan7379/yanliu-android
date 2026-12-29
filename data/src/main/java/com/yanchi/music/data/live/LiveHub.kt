package com.yanchi.music.data.live

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.discover.SourceIssue
import com.yanchi.music.data.source.DanmakuSendResult
import com.yanchi.music.data.source.LiveEmoticon
import com.yanchi.music.data.source.LivePlay
import com.yanchi.music.data.source.LiveSort
import com.yanchi.music.data.source.LiveState
import com.yanchi.music.data.source.SourceRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * 直播的中间层。**直播页只跟它说话，不认 `BilibiliLiveSource` 这个具体类**
 * （念澄 2026-12-27：所有内容源都要经过中间层读，UI 不指定源）。
 *
 * 和 `ContentHub` 同一套调度思路，只是形状更简单：
 * 1. 顺序由 `SourceRegistry.lives()` 给（已经按「开着的源 + 注册顺序」排好），
 *    这里只按顺序走，不重排、不自己算主力。
 * 2. 一源给一页，够 `size` 就停；不够就补下一个源。单源一轮只问一次
 *    （直播推荐是「换一批」语义，同一个源连问两轮会拿到同一批）。
 * 3. 出口固定带 `issues`：空列表时界面才能分清「真没有直播间」和「都挂了」。
 * 4. 去重按 `sourceId + id`：各站房间号会撞，单看 roomid 会把两个站当成同一间。
 *
 * 以后接虎牙/斗鱼，只是 `SourceRegistry.registerLive(...)` 多一行 —— 这个文件一行都不用改。
 */
object LiveHub {

    /**
     * 不支持批量的源，一批同时问几个房间。
     *
     * 不是越大越好：请求仍要过 `HostGate`（`api.bilibili.com` 240ms、其余 80ms），
     * 并发只解决「排队串行时一次取消就全丢」，不解决限速本身。
     */
    private const val STATE_FANOUT = 4


    data class Feed(
        val rooms: List<LiveRoom>,
        val page: Int,
        val hasMore: Boolean,
        /** 这一页有哪几个源掺和了（给日志和「本页来自 XX」用） */
        val answered: List<String> = emptyList(),
        val issues: List<SourceIssue> = emptyList(),
        /**
         * 这一页实际问过几个源（不含「以前就到底了、这次没问」的）。
         * 全空时 `answered` 是空的，界面光看它只能猜「一个源」还是「几个源」——
         * 0.24.4 模拟器上三个源都空，界面却写「这个源」，就是缺这个数。
         */
        val asked: Int = 0,
        /**
         * 这一趟**根本没问**的源（没有搜索/分区这类能力）。
         * 空列表时界面按「都问了、都没有」说；非空就必须点名，别把「没这项能力」说成「都没有」。
         */
        val mute: List<String> = emptyList(),
    )

    /** 记住「哪个源到底了」：同一类+同一个词，翻到空就不用再问它 */
    private val exhausted = HashMap<String, MutableSet<String>>()

    /**
     * 最近一次 [areas] 里**至少给了一类分区**的源 id。
     * 界面用它说一句实话：没分区的源只在「推荐」里出。
     */
    @Volatile
    var areaOwners: List<String> = emptyList()
        private set

    /**
     * 归并组 → 这个组里各源的一级分区（`sourceId` / 源内 parentId / 源内一级名）。
     *
     * 为什么要这张表：点「网游」时要**同时**问 B 站 `parent_area_id=2` 和虎牙 `gameId=网游竞技页`，
     * 两家的 parentId 是各自的站内值，界面拿到的是组名，映射只能在这一层做。
     */
    @Volatile
    private var areaPlan: Map<String, List<Triple<String, String, String>>> = emptyMap()

    /** 某个归并组里有哪些源真的有分区（给界面说「这组只有 X 有」） */
    fun areaOwners(group: String): List<String> =
        areaPlan[group]?.map { it.first }?.distinct().orEmpty()

    /**
     * 当前列表里每个源各有多少间房，按 [answered]（本页真给了数据的源）的顺序排，
     * 列表里出现但 [answered] 没记的源补在后面。给直播页「本页来源」概览用。
     */
    fun sourceCounts(rooms: List<LiveRoom>, answered: List<String> = emptyList()): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Int>()
        for (r in rooms) counts[r.sourceId] = (counts[r.sourceId] ?: 0) + 1
        val out = ArrayList<Pair<String, Int>>(counts.size)
        for (id in answered) {
            val n = counts.remove(id) ?: continue
            out += id to n
        }
        for ((id, n) in counts) out += id to n
        return out
    }

    /**
     * 列表展示顺序：**正在开播的排前面**。
     *
     * 站方按人气排，但人气高的老房里有不少「轮播」（主播下播后循环放录播），这一类
     * `live_status=2`，站方基本不给实时流 —— 排在最前面，用户点进去就是一片网页兜底。
     * 排序口径（稳定排序，同一档里保持站方给的顺序）：
     * `ON` 0 → 状态未知 1（列表接口只回在播房时留空，按在播看待）→ 其它 2 → `ROUND` 3 → `OFF` 4。
     * 只改顺序，不删房间：轮播房卡片上有「轮播」角标，用户愿意看录播还能点。
     */
    fun displayOrder(rooms: List<LiveRoom>): List<LiveRoom> = rooms.sortedBy { statusRank(it.liveStatus) }

    private fun statusRank(status: String): Int = when (status) {
        LiveRoom.STATUS_ON -> 0
        "" -> 1
        LiveRoom.STATUS_ROUND -> 3
        LiveRoom.STATUS_OFF -> 4
        else -> 2
    }

    fun reset(scope: String? = null) {
        if (scope == null) exhausted.clear() else exhausted.remove(scope)
    }

    private fun key(kind: String, keyword: String) = "$kind|${keyword.trim()}"

    suspend fun recommend(page: Int, size: Int = 30): Feed {
        val sources = SourceRegistry.lives()
        if (sources.isEmpty()) {
            return Feed(
                rooms = emptyList(),
                page = page,
                hasMore = false,
                issues = listOf(SourceIssue("", "", "源已关闭", "直播源全被关掉了（内容源里开一个）")),
            )
        }
        return collect(page, size, sources.map { it.id }, key("recommend", "")) { id, p ->
            sources.first { it.id == id }.recommend(p, size)
        }
    }

    suspend fun search(keyword: String, page: Int, size: Int = 30): Feed {
        val kw = keyword.trim()
        if (kw.isEmpty()) return Feed(emptyList(), page, false)
        val sources = SourceRegistry.lives()
        if (sources.isEmpty()) {
            return Feed(
                rooms = emptyList(),
                page = page,
                hasMore = false,
                issues = listOf(SourceIssue("", "", "源已关闭", "直播源全被关掉了（内容源里开一个）")),
            )
        }
        // 没实现 search 的源不进这一趟：让它参与只会多一个「问了、空」，
        // 界面就会把「它没这项能力」说成「它也没有」
        val able = sources.filter { it.searchable }
        val mute = sources.filterNot { it.searchable }.map { it.id }
        if (able.isEmpty()) {
            return Feed(
                rooms = emptyList(), page = page, hasMore = false, mute = mute,
                issues = listOf(
                    SourceIssue(
                        "", "", "没有能搜索的直播源",
                        "${mute.joinToString("、") { SourceRegistry.label(it) }}都还没有搜索接口，" +
                            "站内搜直播间这条走不通",
                    ),
                ),
            )
        }
        return collect(page, size, able.map { it.id }, key("search", kw)) { id, p ->
            able.first { it.id == id }.search(kw, p, size)
        }.copy(mute = mute)
    }

    /**
     * 分区树：问一圈源，按**跨源归并组**合并后交给界面。
     *
     * 输出形状（界面不用改判断）：
     * - 一级：`id = 组名`（如「网游」）、`name = 组名`、`sourceId = ""`（跨源，不属于哪一家）；
     * - 二级：`id = "源id:站内分区id"`（各站 id 会撞，必须带前缀）、`parentId = 组名`、`sourceId = 源id`。
     *
     * 归并组由源自己声明（`LiveArea.group`）：B 站「网游」与虎牙「网游竞技」并成同一个「网游」，
     * 点一次就能同时拿到两家的房间。没有同类的源自己占一组，不会被强行塞进别人的组。
     */
    suspend fun areas(): List<LiveArea> {
        val plan = LinkedHashMap<String, MutableList<Triple<String, String, String>>>()
        val subs = LinkedHashMap<String, MutableList<LiveArea>>()
        val owners = ArrayList<String>()

        for (src in SourceRegistry.lives()) {
            val part = runCatching { src.areas() }.getOrElse { e ->
                YLog.w("live", "分区树 源 ${src.id} 失败：${e.javaClass.simpleName} ${e.message}")
                emptyList()
            }
            if (part.isEmpty()) continue
            owners += src.id
            val parents = part.filter { !it.isChild }
            // 一级：记进 plan（这个组由 src 的这个 parentId 供货）
            for (p in parents) {
                val g = p.groupKey
                plan.getOrPut(g) { mutableListOf() } += Triple(src.id, p.id, p.name)
                subs.getOrPut(g) { mutableListOf() }
            }
            // 二级：parentId 换成组名，id 加源前缀
            for (c in part.filter { it.isChild }) {
                val owner = parents.firstOrNull { it.id == c.parentId }
                val g = owner?.groupKey ?: c.groupKey
                subs.getOrPut(g) { mutableListOf() } += c.copy(
                    id = "${c.sourceId}:${c.id}",
                    parentId = g,
                    parentName = g,
                )
            }
            YLog.i("live", "分区树 源 ${src.id} -> ${part.size} 个（一级 ${parents.size}）")
        }

        areaPlan = plan
        areaOwners = owners

        val out = ArrayList<LiveArea>()
        for ((g, list) in subs) {
            val gPlan = plan[g].orEmpty()
            // 组名后面带一句「哪几家」：同组多源时用户点进去能预期到混排
            val who = gPlan.map { it.first }.distinct()
            out += LiveArea(id = g, name = g, sourceId = "", group = g)
            out += list
            YLog.i("live", "归并组「$g」一级来自 $who，二级 ${list.size} 个")
        }
        return out
    }

    /** byArea / areaSorts 共用的筛选：空 areaId 问整组，否则只问前缀指定的那家 */
    private fun scopedPlan(parentId: String, areaId: String): List<Triple<String, String, String>> {
        val plan = areaPlan[parentId].orEmpty()
        if (areaId.isBlank()) return plan
        val (sid, cid) = splitAreaKey(areaId)
        return plan.filter { it.first == sid }.map { Triple(it.first, it.second, cid) }
    }

    /**
     * 这组 / 这个分区实际会问到的源支持哪些 [LiveSort]。
     * 空 = 没有源支持（例如只有虎牙的二级分区）→ 界面不画「人气 / 最新」，各源保持站点默认。
     */
    fun areaSorts(parentId: String, areaId: String): List<String> {
        val plan = areaPlan[parentId].orEmpty()
        if (plan.isEmpty()) return emptyList()
        val ids = scopedPlan(parentId, areaId).map { it.first }.distinct()
        val sources = SourceRegistry.lives()
        return ids.mapNotNull { sid -> sources.firstOrNull { it.id == sid } }
            .flatMap { it.areaSorts }
            .distinct()
    }

    /**
     * 按分区要一页。`parentId` 现在是**归并组名**（[areas] 给的一级 id）。
     * - `areaId` 空 = 这一组下各源的一级分区**一起问**，混排（这才是「点网游，B站+虎牙都出」）；
     * - `areaId` 非空 = `"源id:站内分区id"`，只问那一家。
     * - `sort` 是 [LiveSort] 键；不支持排序的源忽略它，按站点默认返回。
     */
    suspend fun byArea(
        parentId: String,
        areaId: String,
        page: Int,
        size: Int = 30,
        sort: String = LiveSort.HOT,
    ): Feed {
        val plan = areaPlan[parentId].orEmpty()
        if (plan.isEmpty()) {
            YLog.w("live", "分区组「$parentId」没有来源表（areas 没跑过或这一步换了组），如实回空")
            return Feed(emptyList(), page, hasMore = false)
        }
        val scoped = scopedPlan(parentId, areaId)
        // 一个组里同一个源可能挂了好几个一级分区（B 站「网游」就把 parent=2 和 parent=13「赛事」都并进来了）：
        // 按源聚起来逐个问再拼，不能只取第一个 —— 只取第一个会把「赛事」整段吞掉
        val bySource: Map<String, List<String>> = scoped.groupBy({ it.first }, { it.second })
        val cid = if (areaId.isBlank()) "" else splitAreaKey(areaId).second
        val sources = SourceRegistry.lives()
        val effectiveSort = sort.ifBlank { LiveSort.HOT }
        val scope = key("area", "$parentId/$areaId|$effectiveSort")
        return collect(page, size, bySource.keys.toList(), scope) { id, p ->
            val src = sources.first { it.id == id }
            val picked = ArrayList<LiveRoom>(size)
            for (pid in bySource.getValue(id)) {
                if (picked.size >= size) break
                picked += src.areaRooms(pid, cid, p, size, effectiveSort)
            }
            picked
        }
    }

    /** 我关注的主播直播间：按源顺序各问一遍（站点侧），按 `sourceId:id` 去重。单源失败不影响其它源 */
    suspend fun followed(): List<LiveRoom> {
        val out = ArrayList<LiveRoom>()
        val seen = HashSet<String>()
        for (src in SourceRegistry.lives()) {
            val part = runCatching { src.followed() }.getOrElse { e ->
                YLog.w("live", "关注列表 源 ${src.id} 失败：${e.javaClass.simpleName} ${e.message}")
                emptyList()
            }
            for (r in part) {
                if (seen.add("${r.sourceId}:${r.id}")) out += r
            }
        }
        // 关注列表同理：开播的排前面，未开播/轮播沉到下面
        return displayOrder(out)
    }

    /** 站点侧关注 / 取关（best-effort，本地关注表由上层先落）。无源 / 不支持 / 异常都回 false */
    suspend fun setFollow(room: LiveRoom, on: Boolean): Boolean {
        val src = SourceRegistry.live(room.sourceId) ?: return false
        return runCatching { src.setFollow(room.id, on) }.getOrElse { e ->
            YLog.w("live", "关注同步 ${room.sourceId}/${room.id} 抛错：${e.javaClass.simpleName} ${e.message}")
            false
        }
    }

    /** 查一个房间此刻的状态（在播态 / 开播时间 / 人气）。null = 查不到 / 源不支持 */
    suspend fun state(room: LiveRoom): LiveState? {
        if (room.id.isBlank()) return null
        val src = SourceRegistry.live(room.sourceId) ?: return null
        return runCatching { src.state(room.id) }.getOrElse { e ->
            YLog.w("live", "房间状态 ${room.sourceId}/${room.id} 抛错：${e.javaClass.simpleName} ${e.message}")
            null
        }
    }

    /** 轻量查一个房间是否在播。null = 查不到 / 源不支持（轮询方跳过，不误判下播） */
    suspend fun isLive(room: LiveRoom): Boolean? = state(room)?.isLive

    /**
     * 批量问一批房间的状态，**key = `sourceId:id`**（和 `LiveFollowRules.key` 同一口径）。
     *
     * 这是「关注了 100 多个主播，每 2 分钟问一遍谁开播了」的那条路。以前逐个 `state()`：
     * 单房一次请求，又过 `api.bilibili.com` 的 240ms 慢档限速，100 间 ≈ 24 秒，
     * 中间一切页面整批被取消（日志里两大段 100 行 was cancelled 就是它）。
     *
     * 现在的走法：**按源分组** → 源支持 [LiveSource.states] 就一次问完（B 站 30 一批）；
     * 不支持的源在组内分批并发，每批 [STATE_FANOUT] 个，既不全挤在限速队列里，
     * 也不把 100 个请求同时压出去。
     *
     * 查不到的房间**不进返回值**（源层约定），上层 `?: continue` —— 不误判下播。
     */
    suspend fun states(rooms: List<LiveRoom>): Map<String, LiveState> {
        if (rooms.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, LiveState>()
        for ((sid, list) in rooms.groupBy { it.sourceId }) {
            val src = SourceRegistry.live(sid) ?: continue
            val ids = list.map { it.id }.filter { it.isNotBlank() }.distinct()
            if (ids.isEmpty()) continue
            val batch = runCatching { src.states(ids) }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                YLog.w("live", "批量状态 ${sid} 失败：${e.javaClass.simpleName} ${e.message}")
                emptyMap()
            }
            for ((rid, st) in batch) out["$sid:$rid"] = st
            // 批量没覆盖到的（源不支持批量 / 这一批里被漏掉的）逐个补，别让这些房间一直是「没问到」
            val left = ids.filter { batch[it] == null }
            if (left.isNotEmpty()) {
                val one = coroutineScope {
                    val pairs = ArrayList<Pair<String, LiveState?>>(left.size)
                    for (chunk in left.chunked(STATE_FANOUT)) {
                        pairs += chunk.map { rid ->
                            async {
                                val st = runCatching { src.state(rid) }.getOrElse { e ->
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    YLog.w("live", "房间状态 ${sid}/${rid} 抛错：${e.javaClass.simpleName} ${e.message}")
                                    null
                                }
                                rid to st
                            }
                        }.awaitAll()
                    }
                    pairs
                }
                for ((rid, st) in one) if (st != null) out["$sid:$rid"] = st
            }
        }
        return out
    }

    /**
     * 取一个可播地址。**界面拿到的是一间房 + 它的 sourceId，不是某个具体的源类**。
     *
     * 返回 null 有三种原因（未开播 / 源没这能力 / 取流失败），三种在界面上走同一条兜底：
     * 回落站方网页。所以这里不细分，只把原因写进日志，播不播得动由 [LivePlay.playable] 判。
     */
    /**
     * 兜底网页地址：问房间所属的源要，**界面不按 `sourceId` 拼 URL**。
     *
     * 空 = 这个源没有网页可回落（或它压根没注册），界面直说「没有网页地址」，
     * 不自己拼一个可能 404 的地址糊上去。
     */
    fun webUrl(room: LiveRoom): String {
        val src = SourceRegistry.live(room.sourceId) ?: return ""
        return runCatching { src.webUrl(room.id) }.getOrDefault("").ifBlank { "" }
    }

    suspend fun play(sourceId: String, roomId: String, quality: String = ""): LivePlay? {        if (roomId.isBlank()) return null
        val src = SourceRegistry.live(sourceId)
        if (src == null) {
            YLog.w("live", "取流找不到源 $sourceId（room=$roomId）")
            return null
        }
        return runCatching { src.play(roomId, quality) }.getOrElse { e ->
            YLog.w("live", "取流 $sourceId/$roomId 抛错：${e.javaClass.simpleName} ${e.message}")
            null
        }.also {
            if (it == null) YLog.i("live", "取流 $sourceId/$roomId 没有可播地址，界面走网页兜底")
            else YLog.i("live", "取流 $sourceId/$roomId -> ${it.format} ${it.line}（可播 ${it.playable}）")
        }
    }

    /**
     * 这个房间的直播弹幕。**界面只问这里**，不问 `BilibiliLiveSource`。
     *
     * null = 这个源还没有弹幕能力 —— 界面就不画弹幕层，也不写「这个源没有弹幕」这种解释
     * （没有弹幕层的直播间本来就该是干净的画面）。
     *
     * 和 [play] 一样按 `sourceId` 找源，但不做任何兜底：弹幕没有「换一个源试试」这回事，
     * 房间是哪个站的，弹幕就只能是哪个站的。
     */
    fun danmaku(room: LiveRoom): Flow<LiveDanmaku>? {
        if (room.id.isBlank()) return null
        val src = SourceRegistry.live(room.sourceId) ?: return null
        val f = runCatching { src.danmakuFlow(room.id) }.getOrElse { e ->
            YLog.w("live", "弹幕 ${room.sourceId}/${room.id} 取流抛错：${e.javaClass.simpleName} ${e.message}")
            null
        }
        if (f != null) YLog.i("live", "弹幕 ${room.sourceId}/${room.id} 有实时能力，界面开弹幕层")
        return f
    }

    /**
     * 这个房间所属的源能不能发弹幕。界面只问这里，不认站。
     * false = 不画输入条（画了就是点了没反应的摆设）。
     */
    fun danmakuSendable(room: LiveRoom): Boolean {
        if (room.id.isBlank()) return false
        val src = SourceRegistry.live(room.sourceId) ?: return false
        return runCatching { src.danmakuSendable }.getOrDefault(false)
    }

    /** 这个房间能用的平台表情；源不支持/没登录/网络失败都收敛成空表，界面退回 Unicode 码表 */
    suspend fun emoticons(room: LiveRoom): List<LiveEmoticon> {
        if (room.id.isBlank()) return emptyList()
        val src = SourceRegistry.live(room.sourceId) ?: return emptyList()
        return runCatching { src.emoticons(room.id) }.getOrElse { e ->
            YLog.w("live", "表情 ${room.sourceId}/${room.id} 取失败：${e.javaClass.simpleName} ${e.message}")
            emptyList()
        }
    }

    /** 发弹幕字数上限，界面照着卡，不自己编一个数 */
    fun danmakuMaxLen(room: LiveRoom): Int {
        if (room.id.isBlank()) return 0
        val src = SourceRegistry.live(room.sourceId) ?: return 0
        return runCatching { src.danmakuMaxLen }.getOrDefault(0)
    }

    /**
     * 替用户发一条弹幕。**只做转发**：销号/风控/长度这些属于站点侧，由源的返回说明白。
     * 源不认 / 抛错都收敛成 [DanmakuSendResult.Failed]，界面照实显示那一句。
     */
    suspend fun sendDanmaku(room: LiveRoom, text: String): DanmakuSendResult {
        if (room.id.isBlank()) return DanmakuSendResult.Failed("房间号为空")
        val src = SourceRegistry.live(room.sourceId)
            ?: return DanmakuSendResult.Failed("找不到这个源的实现")
        val r = runCatching { src.sendDanmaku(room.id, text) }.getOrElse { e ->
            YLog.w("live", "发弹幕 ${room.sourceId}/${room.id} 抛错：${e.javaClass.simpleName} ${e.message}")
            DanmakuSendResult.Failed("发送出错：${e.message ?: e.javaClass.simpleName}")
        }
        YLog.i("live", "发弹幕 ${room.sourceId}/${room.id} -> $r")
        return r
    }

    /**
     * 拆二级分区的出口值 `"源id:站内分区id"`。
     * 不带前缀（老数据 / 单源）时源 id 为空串，原值原样当分区 id 用。
     */
    internal fun splitAreaKey(areaId: String): Pair<String, String> {
        val cut = areaId.indexOf(':')
        return if (cut > 0) areaId.substring(0, cut) to areaId.substring(cut + 1) else "" to areaId
    }

    private suspend fun collect(
        page: Int,
        size: Int,
        order: List<String>,
        scope: String,
        ask: suspend (id: String, page: Int) -> List<LiveRoom>,
    ): Feed {
        val done = exhausted.getOrPut(scope) { mutableSetOf() }
        val out = ArrayList<LiveRoom>(size)
        val seen = HashSet<String>()
        val answered = ArrayList<String>(order.size)
        val issues = ArrayList<SourceIssue>(order.size)
        var asked = 0

        for (id in order) {
            if (out.size >= size) break
            if (id in done) continue
            asked++
            val part = try {
                ask(id, page)
            } catch (e: Throwable) {
                issues += SourceIssue(id, id, "接口没给", e.message ?: e.javaClass.simpleName)
                YLog.w("live", "${scope} 源 $id 第 ${page + 1} 页失败：${e.javaClass.simpleName} ${e.message}")
                continue
            }
            if (part.isEmpty()) {
                // 这个源这一页没东西 = 到底了，后面的页不再问它
                done += id
                YLog.i("live", "${scope} 源 $id 第 ${page + 1} 页空，记为到底")
                continue
            }
            if (answered.isEmpty() || answered.last() != id) answered += id
            var took = 0
            for (r in part) {
                if (out.size >= size) break
                if (!seen.add("${r.sourceId}:${r.id}")) continue
                out += r
                took++
            }
            YLog.i("live", "${scope} 源 $id 第 ${page + 1} 页 ${part.size} 条，收下 $took")
        }
        return Feed(
            displayOrder(out), page,
            hasMore = out.isNotEmpty(), answered = answered, issues = issues, asked = asked,
        )
    }
}
