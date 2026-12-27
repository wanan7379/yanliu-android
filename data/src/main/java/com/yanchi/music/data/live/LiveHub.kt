package com.yanchi.music.data.live

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.discover.SourceIssue
import com.yanchi.music.data.source.LivePlay
import com.yanchi.music.data.source.SourceRegistry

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

    data class Feed(
        val rooms: List<LiveRoom>,
        val page: Int,
        val hasMore: Boolean,
        /** 这一页有哪几个源掺和了（给日志和「本页来自 XX」用） */
        val answered: List<String> = emptyList(),
        val issues: List<SourceIssue> = emptyList(),
    )

    /** 记住「哪个源到底了」：同一类+同一个词，翻到空就不用再问它 */
    private val exhausted = HashMap<String, MutableSet<String>>()

    /**
     * 最近一次 [areas] 里**真正给出分区**的源 id。
     *
     * 直播页要拿它说一句话：虎牙/斗鱼没有分区接口（B46/L14 实测），
     * 用户把主力源设成虎牙、再点一个分区 chip，画面就只剩 B 站的内容 ——
     * 看起来像「主力源没生效」，其实是那次查询虎牙压根没有这个分区维度。
     * 界面读它拼一句「分区只有 B站 提供」，让这件事在界面上成立，而不是让用户猜。
     */
    @Volatile
    var areaOwners: List<String> = emptyList()
        private set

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
        return collect(page, size, sources.map { it.id }, key("search", kw)) { id, p ->
            sources.first { it.id == id }.search(kw, p, size)
        }
    }

    /**
     * 分区树：问一圈源，把各自的分区摊平成一个列表（一级在前、二级紧随其后）。
     * 界面只认「一级 = parentId 为空的那些」，不认哪个站。
     */
    suspend fun areas(): List<LiveArea> {
        val out = ArrayList<LiveArea>()
        val owners = ArrayList<String>()
        for (src in SourceRegistry.lives()) {
            val part = runCatching { src.areas() }.getOrElse { e ->
                YLog.w("live", "分区树 源 ${src.id} 失败：${e.javaClass.simpleName} ${e.message}")
                emptyList()
            }
            if (part.isEmpty()) continue
            owners += src.id
            // 一父一组地插：一级紧跟它的二级，界面按 parentId 切的时候不用再排序
            val parents = part.filter { !it.isChild }
            for (p in parents) {
                out += p
                out += part.filter { it.parentId == p.id }
            }
            YLog.i("live", "分区树 源 ${src.id} -> ${part.size} 个（一级 ${parents.size}）")
        }
        areaOwners = owners
        return out
    }

    /** 按分区要一页。只有一个源有这能力时就直接问它；多源时按注册顺序混（同 [recommend] 的规矩） */
    suspend fun byArea(parentId: String, areaId: String, page: Int, size: Int = 30): Feed {
        val scope = key("area", "$parentId/$areaId")
        val sources = SourceRegistry.lives()
        return collect(page, size, sources.map { it.id }, scope) { id, p ->
            sources.first { it.id == id }.areaRooms(parentId, areaId, p, size)
        }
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

    suspend fun play(sourceId: String, roomId: String, quality: String = ""): LivePlay? {
        if (roomId.isBlank()) return null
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

        for (id in order) {
            if (out.size >= size) break
            if (id in done) continue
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
        return Feed(out, page, hasMore = out.isNotEmpty(), answered = answered, issues = issues)
    }
}
