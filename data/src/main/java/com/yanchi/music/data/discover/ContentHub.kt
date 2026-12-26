package com.yanchi.music.data.discover

import com.yanchi.music.core.coroutines.io
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.ArtistDetail
import com.yanchi.music.data.model.ArtistHit
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** 一次列表请求里的一个失败。界面拿它分辨「真没有」和「都挂了」，不用认识各源异常类型 */
data class SourceIssue(
    val sourceId: String,
    val displayName: String,
    /** `FailKind.label`：需要登录 / 网络风控 / 需要会员 / 接口没给 / 没有结果 */
    val label: String,
    val detail: String,
)

/**
 * 统一的一页数据。
 *
 * `items` 是这一页**新增**的条目：已跨源去重、也已与前面几页去重，界面直接
 * `results + items` 就行，不用再 distinct，也不用自己算 hasMore。
 */
data class Paged<T>(
    val items: List<T>,
    val page: Int,
    val pageSize: Int,
    val hasMore: Boolean,
    /** 这一页真正出了数据的源（按出现顺序） */
    val answered: List<String> = emptyList(),
    val issues: List<SourceIssue> = emptyList(),
) {
    val isEmpty: Boolean get() = items.isEmpty()
}

/**
 * 中间层：**UI 只跟它说话**。
 *
 * 以前界面自己拼：取一排源 → 并发 `src.search()` → 手动 merge / distinctBy / 自己算 hasMore，
 * 翻页再抄一遍同样的逻辑。同一套合并代码有三份（搜索、翻页、分区卡片），
 * 而各源分页语义不一样（0 起 / 没分页 / 只给一屏），每份都得各对付一次。
 *
 * 这一层做四件事：
 * 1) **主力源先上、备用源补量**：按 `primaryFirst` 的顺序走，够 [size] 条就停；
 *    不够才轮到下一个源，直到凑满或全部到底。
 * 2) **统一分页**：调用方只给页码，各源自己的游标在这里维护。同查询第二次进来接着往下翻，
 *    不会每次从第一页重拿，也就不会「翻一页全是刚看过的」。
 * 3) **统一去重**：歌曲按「标题 + 歌手」，卡片按 id；跨页也记住已发出去的条目。
 * 4) **统一失败**：各源异常收敛成 [SourceIssue]，空列表时界面能分清「真没有」和「都挂了」。
 *
 * 不碰取流、不碰播放队列——那是 `PlaybackController` 的事，源仍按 `song.sourceId` 各自解析。
 */
object ContentHub {

    /** 记住多少个查询的游标。搜索页 + 分区卡 + 听书/电台，8 个够用 */
    private const val MAX_CURSORS = 8

    private const val LOG = "hub"

    /**
     * 一个查询的翻页游标：每个源翻到第几页、谁已到底、已发出去过哪些 key。
     *
     * `emitted` 是必须的：不同源结果会重叠（同一首《晴天》好几家都有），
     * 不跨页记就会「翻第二页，出来一半是刚才那几首」。
     */
    private class Cursor {
        val nextPage = HashMap<String, Int>()
        val exhausted = HashSet<String>()
        val emitted = HashSet<String>()

        /** 源顺序第一次确定后不再改：中途换主力源不该把已发出去的页序打乱 */
        var order: List<String> = emptyList()

        fun pageOf(id: String): Int = nextPage[id] ?: 0
        fun advance(id: String) { nextPage[id] = pageOf(id) + 1 }
        fun done(id: String) = id in exhausted
    }

    /** 访问顺序的 LRU；锁只包住取得游标那一瞬，不包网络请求 */
    private val cursors = object : LinkedHashMap<String, Cursor>(MAX_CURSORS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cursor>): Boolean =
            size > MAX_CURSORS
    }

    private fun cursor(key: String, order: List<String>): Cursor = synchronized(cursors) {
        val c = cursors.getOrPut(key) { Cursor() }
        if (c.order.isEmpty()) c.order = order
        c
    }

    /** 换词/换模式时清掉游标，别把上一个词的页码带过来 */
    fun reset() {
        synchronized(cursors) { cursors.clear() }
    }

    // ---------------- 歌曲 ----------------

    /**
     * 搜歌：主力源先给，不够由备用源补到 [size]。
     *
     * @param slot 决定谁算主力（音乐 / 听书 / 电台）
     * @param page 从 0 起，是**这个查询**的页码（不是各源自己的页码）
     */
    suspend fun songs(
        slot: SourceSlot,
        keyword: String,
        page: Int,
        size: Int,
        sources: List<MusicSource>? = null,
    ): Paged<Song> = fill(
        key = "songs|${slot.key}|${keyword.trim()}",
        page = page,
        size = size,
        list = sources ?: defaultSources(slot),
    ) { src, p, n -> src.search(keyword, p, n) } .also { r ->
        if (r.items.isNotEmpty() || r.issues.isNotEmpty()) {
            YLog.i(
                LOG,
                "songs p$page 「$keyword」-> ${r.items.size} 条 " +
                    "(${r.answered.joinToString("/").ifEmpty { "无" }}) hasMore=${r.hasMore}" +
                    if (r.issues.isEmpty()) "" else " 失败:${r.issues.joinToString("、")}",
            )
        }
    }

    // ---------------- 卡片 ----------------

    suspend fun albums(
        kind: MediaKind,
        keyword: String,
        page: Int,
        size: Int,
        sources: List<MusicSource>? = null,
    ): Paged<AlbumHit> = fill(
        key = "albums|${kind.name}|${keyword.trim()}",
        page = page,
        size = size,
        list = (sources ?: defaultSources(slotOf(kind))).filter { kind in it.kinds },
        idOf = { "${it.sourceId}|${it.id}" },
    ) { src, p, n -> src.albumCards(kind, keyword, n, p) }

    suspend fun artists(
        keyword: String,
        page: Int,
        size: Int,
        sources: List<MusicSource>? = null,
    ): Paged<ArtistHit> = fill(
        key = "artists|${keyword.trim()}",
        page = page,
        size = size,
        list = sources ?: defaultSources(SourceSlot.MUSIC),
        idOf = { "${it.sourceId}|${it.id}" },
    ) { src, p, n -> src.artistCards(keyword, n, p) }

    // ---------------- 视频 / MV ----------------

    /**
     * 视频 / MV 搜索。
     *
     * 以前这两个 tab 是**唯一没进中间层**的列表：`SearchController` 自己并发问
     * B 站与抖音、自己 `distinctBy { id }`、自己算 `hasMore = biliVideos.size >= 18`。
     * 后果是「抖音开着、B 站关掉」时那一屏翻不动（hasMore 只看 B 站），
     * 而两家 id 空间（bvid / aweme_id）本来不撞，去重却要靠调用方记得写。
     *
     * @param slot 视频还是 MV：两个槽各有自己的主力源与游标，互不串页
     */
    suspend fun videos(
        slot: SourceSlot,
        keyword: String,
        page: Int,
        size: Int,
        sources: List<MusicSource>? = null,
    ): Paged<MvItem> = fill(
        key = "videos|${slot.key}|${keyword.trim()}",
        page = page,
        size = size,
        list = sources ?: defaultSources(slot),
        idOf = { "${it.sourceId}|${it.id}" },
    ) { src, p, n -> src.videoSearch(keyword, p, n, mvOnly = slot == SourceSlot.MV) }.also { r ->
        if (r.items.isNotEmpty() || r.issues.isNotEmpty()) {
            YLog.i(
                LOG,
                "videos/${slot.key} p$page 「$keyword」-> ${r.items.size} 条 " +
                    "(${r.answered.joinToString("/").ifEmpty { "无" }}) hasMore=${r.hasMore}",
            )
        }
    }

    /** 发现页「MV / 视频」这一栏的默认流（跟视频搜索同一套补量与去重，只是问的是 [MusicSource.mvFeed]） */
    suspend fun mvFeed(
        slot: SourceSlot,
        page: Int,
        size: Int,
        sources: List<MusicSource>? = null,
    ): Paged<MvItem> = fanOut(
        key = "mvfeed|${slot.key}",
        page = page,
        size = size,
        list = sources ?: defaultSources(slot),
        perSource = size,
        idOf = { "${it.sourceId}|${it.id}" },
    ) { src, p, n -> src.mvFeed(p, n) }

    // ---------------- 发现页的流（听书 / 电台 / 视频） ----------------

    /**
     * 发现页「默认流」：每源各问一次、再**轮转混合**。
     *
     * 和 [albums] 的差别不是参数，是策略：搜索只要够数（主力源先给满），
     * 发现页是浏览场景，一家给满一屏会让「换一批」看起来永远只来自一个平台。
     * 所以这里保留各平台都露脸的混合，但**游标、去重、失败收敛和别的列表共用一套**。
     *
     * @param perSource 每个源这一页最多出几张（默认 12：主力给半屏，其余分剩下的）
     */
    suspend fun feed(
        kind: MediaKind,
        page: Int,
        size: Int,
        sources: List<MusicSource>? = null,
        perSource: Int = 12,
    ): Paged<AlbumHit> = fanOut(
        key = "feed|${kind.name}",
        page = page,
        size = size,
        list = sources ?: defaultSources(slotOf(kind)),
        perSource = perSource,
        idOf = { "${it.sourceId}|${it.kind}|${it.id}" },
    ) { src, p, n -> src.albumFeed(kind, p, n) }

    // ---------------- 单个对象：先问 id 的来源，再按主力顺序兜底 ----------------

    /**
     * 音乐人页。
     *
     * [fromSourceId] 是这张歌手卡的来源：各站歌手 id 都是裸数字，**跨站会撞**
     * （酷狗 3520 是周杰伦，网易云 3520 未必是同一人），所以先问它，问不到才兜底。
     */
    suspend fun artistDetail(
        artistId: String,
        fromSourceId: String? = null,
        sources: List<MusicSource>? = null,
    ): ArtistDetail? {
        for (src in orderWith(fromSourceId, sources ?: defaultSources(SourceSlot.MUSIC))) {
            val got = try {
                src.artistDetail(artistId)
            } catch (e: Throwable) {
                YLog.w(LOG, "${src.id} 音乐人 $artistId 失败：${e.message}")
                null
            }
            if (got != null) {
                YLog.i(LOG, "音乐人 ${got.name}($artistId) 来自 ${src.displayName}")
                return got
            }
        }
        return null
    }

    suspend fun albumDetail(
        albumId: String,
        fromSourceId: String? = null,
        sources: List<MusicSource>? = null,
    ): AlbumDetail? {
        val pool = sources ?: SourceRegistry.online().filter { SourceToggle.isEnabled(it.id) }
        for (src in orderWith(fromSourceId, pool)) {
            val got = try {
                src.albumDetail(albumId)
            } catch (e: Throwable) {
                YLog.w(LOG, "${src.id} 专辑 $albumId 失败：${e.message}")
                null
            }
            if (got != null) {
                YLog.i(LOG, "专辑 ${got.name}($albumId) 来自 ${src.displayName}")
                return got
            }
        }
        return null
    }

    // ---------------- 内部 ----------------

    /** 数据层的类 → 配置上的槽位。`VIDEO` 归视频槽（MV 是它的另一档，只是配了不同的主力源） */
    private fun slotOf(kind: MediaKind): SourceSlot = when (kind) {
        MediaKind.AUDIO -> SourceSlot.MUSIC
        MediaKind.VIDEO -> SourceSlot.VIDEO
        MediaKind.AUDIOBOOK -> SourceSlot.AUDIOBOOK
        MediaKind.RADIO -> SourceSlot.RADIO
    }

    private fun defaultSources(slot: SourceSlot): List<MusicSource> = SourceRegistry.primaryFirst(
        slot,
        if (slot == SourceSlot.MUSIC) SourceRegistry.enabledMusicSites()
        else SourceRegistry.enabled(SourceRegistry.kindOf(slot)),
    )

    private fun orderWith(hint: String?, list: List<MusicSource>): List<MusicSource> =
        if (hint.isNullOrBlank()) list else list.sortedBy { if (it.id == hint) 0 else 1 }

    /**
     * 补量主循环。
     *
     * 一个源一轮最多给 [size] 条；给不满就当它这一页到底（各站都是「不足一屏 = 没有下一页」）。
     * 一个源最多连问两轮：第二轮是给「这一页全是重复」留的余地，再多就是拿着同一个源反复打。
     */
    private suspend fun <T> fill(
        key: String,
        page: Int,
        size: Int,
        list: List<MusicSource>,
        idOf: (T) -> String = { it.toString() },
        ask: suspend (MusicSource, Int, Int) -> List<T>,
    ): Paged<T> {
        if (list.isEmpty()) {
            return Paged(emptyList(), page, size, hasMore = false)
        }
        val cur = cursor(key, list.map { it.id })
        val out = ArrayList<T>(size)
        val answered = ArrayList<String>()
        val issues = ArrayList<SourceIssue>()
        val byId = list.associateBy { it.id }

        // 固定顺序走一遍；游标建立之后才启用的源追加到队尾
        val sequence = cur.order.mapNotNull { byId[it] } + list.filter { it.id !in cur.order }

        loop@ for (src in sequence) {
            if (out.size >= size) break@loop
            if (cur.done(src.id)) continue
            var rounds = 0
            while (out.size < size && rounds < 2) {
                rounds++
                val p = cur.pageOf(src.id)
                val got = try {
                    ask(src, p, size)
                } catch (e: Throwable) {
                    val f = Fails.of(e)
                    issues += SourceIssue(src.id, src.displayName, f.kind.label, f.detail)
                    YLog.w(LOG, "${src.id} 「$key」第 $p 页失败[${f.kind.label}]：${f.detail}")
                    cur.exhausted += src.id
                    continue@loop
                }
                cur.advance(src.id)
                if (got.isEmpty()) {
                    cur.exhausted += src.id
                    continue@loop
                }
                var fresh = 0
                for (x in got) {
                    // 有的源不认 size（给了 20 条就要 10 条），这里按调用方要的量截断，
                    // 不然「补到满页」会变成「补过头」，界面上一页忽多忽少
                    if (out.size >= size) break
                    if (cur.emitted.add(idOf(x))) {
                        out += x
                        fresh++
                    }
                }
                // 出过数据就立刻记「这一页它答了」——不能等 while 走完再记：
                // 给了 2 条就到底的源会走 continue 分支，末尾那句永远轮不到它
                if (fresh > 0 && answered.lastOrNull() != src.id) answered += src.id
                if (got.size < size) {
                    // 不满一页 = 这个源到底了，立刻收队：下面那轮「整页全是重复」的重试是给
                    // 「满页但全撞车」留的余地，对一个已经到底的源再问一次只会白打一次网络
                    cur.exhausted += src.id
                    continue@loop
                }
                if (fresh == 0) continue@loop
            }
        }

        val hasMore = out.size >= size || cur.order.any { !cur.done(it) }
        return Paged(out, page, size, hasMore, answered, issues)
    }

    /**
     * 扇出 + 轮转混合（发现页的流用）。
     *
     * 和 [fill] 的分工：那边是「主力源先给满，不够才找下一家」（搜索），
     * 这边是「每家各交一批，然后第 1 轮各取 1 张、第 2 轮再各取 1 张」（浏览）。
     *
     * 共用的仍是同一套：源顺序按调用方给的列表、去重键跨页记忆、失败收敛成 [SourceIssue]。
     * 各源**并发**问：发现页有两三家源，串行会让首屏等两三倍。
     */
    private suspend fun <T> fanOut(
        key: String,
        page: Int,
        size: Int,
        list: List<MusicSource>,
        perSource: Int,
        idOf: (T) -> String,
        ask: suspend (MusicSource, Int, Int) -> List<T>,
    ): Paged<T> = io {
        if (list.isEmpty()) return@io Paged(emptyList(), page, size, hasMore = false)
        // 这里**不用**跨页的 emitted：发现页的 page 0 是可以被「换一批」再问一次的，
        // 跨页记住会把它整页过滤成空。页内去重足够——不同页码本来就该是不同内容。
        val seen = HashSet<String>()
        val sequence = list

        val issues = ArrayList<SourceIssue>()
        val answered = ArrayList<String>()
        // 保序并发：结果按源的顺序排，混合时「第一家的第一张」在左
        val slices = coroutineScope {
            sequence.map { src ->
                async {
                    runCatching { ask(src, page, perSource) }
                        .onFailure { e ->
                            val f = Fails.of(e)
                            synchronized(issues) {
                                issues += SourceIssue(src.id, src.displayName, f.kind.label, f.detail)
                            }
                            YLog.w(LOG, "${src.id} 「$key」第 $page 页失败[${f.kind.label}]：${f.detail}")
                        }
                        .getOrDefault(emptyList())
                }
            }.awaitAll()
        }

        var anyFull = false
        slices.forEachIndexed { i, got ->
            if (got.isEmpty()) return@forEachIndexed
            if (got.size >= perSource) anyFull = true
            answered += sequence[i].id
        }

        val out = ArrayList<T>(size)
        val ptr = IntArray(slices.size)
        var progressed = true
        while (progressed && out.size < size) {
            progressed = false
            for (i in slices.indices) {
                val s = slices[i]
                while (ptr[i] < s.size) {
                    val item = s[ptr[i]++]
                    if (seen.add(idOf(item))) {
                        out += item
                        progressed = true
                        break
                    }
                }
                if (out.size >= size) break
            }
        }
        Paged(out, page, size, hasMore = anyFull, answered = answered, issues = issues)
    }
}
