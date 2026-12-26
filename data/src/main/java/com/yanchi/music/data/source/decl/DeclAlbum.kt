package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 多类型内容的「卡」与「展开」：专辑、有声书、电台、主播频道。
 *
 * 这些站的卡片接口和搜索接口是两套（字段名不同、有的还要多问一次容器详情），
 * 但形态和搜索一样——取一页、切行、按字段规则映射，所以复用 `DeclText` 的取值管道，
 * 只是把结果装成 [AlbumHit] / [AlbumDetail] 而不是 [Song]。
 *
 * `albumDetail(id)` 只有 id、没有 kind，所以按 `albums` 的书写顺序逐个试，
 * 第一个能回来的算数（一个源同时有听书和电台时，两边的 id 形状不会撞）。
 */
internal class DeclAlbum(
    private val cfg: SourceConfig,
    private val id: String,
    private val vars: DeclVars,
    private val net: DeclNet,
) {

    private val log: String get() = "decl/$id"

    // ---------------- 专辑 / 主播 / 频道（多类型）----------------

    /**
     * 这一类内容的卡。配置里 `albums.RADIO.card` 就是一套缩小的 search：
     * `id` 当卡片 id、`title` 当名字、`cover`/`artist`/`size` 选填。
     */
    suspend fun albumCards(kind: MediaKind, keyword: String, size: Int, page: Int = 0): List<AlbumHit> {
        val spec = cfg.albums[kind.name] ?: return emptyList()
        return cardsOf(spec, keyword, size, page)
    }

    /**
     * 换一批：没有榜单接口的站靠一组热词轮流搜（荔枝的 12 个词以前写死在代码里）。
     * `page` 决定用哪一批词，`perPage` 决定一批几个，结果按 id 去重合并。
     */
    suspend fun albumFeed(kind: MediaKind, page: Int, size: Int): List<AlbumHit> {
        val spec = cfg.albums[kind.name] ?: return emptyList()
        val feed = cfg.feeds[kind.name] ?: return cardsOf(spec, "", size, page)
        val words = feed.words
        if (words.isEmpty()) return emptyList()
        val per = feed.perPage.coerceIn(1, words.size)
        val idx = (page * per) % words.size
        val batch = (0 until per).map { words[(idx + it) % words.size] }
        val out = LinkedHashMap<String, AlbumHit>()
        batch.forEach { w -> cardsOf(spec, w, size).forEach { out.putIfAbsent(it.id, it) } }
        YLog.i(log, "$id ${kind.name} 换一批 page=$page 词=${batch.joinToString("/")} -> ${out.size} 个")
        return out.values.toList()
    }

    private suspend fun cardsOf(
        spec: AlbumSpec,
        keyword: String,
        size: Int,
        page: Int = 0,
    ): List<AlbumHit> {
        val s = spec.card
        val ctx = vars.ctxFor(keyword, page, size)
        return runCatching {
            val body = net.fetchWithRetry(s, ctx)
            rowsIn(body, s).mapNotNull { row ->
                val cid = fieldOf(row, s, "id") ?: return@mapNotNull null
                val name = fieldOf(row, s, "title") ?: fieldOf(row, s, "name") ?: return@mapNotNull null
                AlbumHit(
                    id = cid,
                    name = name,
                    coverUrl = fieldOf(row, s, "cover"),
                    artist = fieldOf(row, s, "artist").orEmpty(),
                    size = fieldOf(row, s, "size")?.toLongOrNull() ?: 0L,
                    sourceId = id,
                    kind = spec.kind,
                    paid = fieldOf(row, s, "paid")?.let { it == "1" || it.equals("true", true) } ?: false,
                )
            }.distinctBy { it.id }.take(size)
        }.onFailure {
            YLog.w(log, "$id 取 ${spec.kind} 卡失败：${it.message}")
        }.getOrDefault(emptyList())
    }

    /**
     * 展开这张卡。`albumDetail(id)` 只有一个 id、没有 kind，所以按 `albums` 的书写顺序逐个试，
     * 第一个能给回来的算数（一个源同时有听书和电台时，两边的 id 形状不会撞）。
     */
    suspend fun albumDetail(albumId: String): AlbumDetail? {
        for ((_, spec) in cfg.albums) {
            val d = spec.detail ?: continue
            val got = runCatching { detailOf(d, spec, albumId) }.getOrElse { e ->
                YLog.w(log, "$id 展开 ${spec.kind} $albumId 失败：${e.message}")
                null
            }
            if (got != null) return got
        }
        return null
    }

    private suspend fun detailOf(d: AlbumDetailSpec, spec: AlbumSpec, albumId: String): AlbumDetail? {
        val s = d.songs
        val ctx = vars.vars() + mapOf(
            "albumId" to albumId,
            "id" to albumId,
            "keyword" to "",
            "page" to "0",
            "page1" to "1",
            "offset" to "0",
            "size" to "200",
        )

        // 1) 容器信息先取：写了 info 就从另一个接口拿（蜻蜓的频道信息和节目列表是两个 URL），
        //    没写就用曲目那份响应。info 拉失败不阻断展开——曲目比标题重要
        val infoBody = d.info?.let { i ->
            runCatching { net.fetchWithRetry(i, ctx) }.getOrElse { e ->
                YLog.w(log, "$id 展开 ${spec.kind} 取容器信息失败：${e.message}")
                null
            }
        }
        val infoRoot = infoBody?.let { b ->
            runCatching { AppJson.parseToJsonElement(b) }.getOrNull()
        }
        // `meta` 里的每条路径顺便当变量暴露成 `${info.<键>}`：
        // 节目行里没有频道名和封面，那两个值只能从这份响应引进来
        val infoVars = d.meta.mapNotNull { (k, p) ->
            if (p.startsWith("text:")) return@mapNotNull null
            infoRoot?.let { JsonPath.text(it, p) }?.let { "info.$k" to it }
        }.toMap()

        // 2) 曲目：可能要多页（蜻蜓频道一页 30 集，首屏要 3 页）。按 id 去重，页数不够不报错
        val songs = LinkedHashMap<String, Song>()
        val pages = d.pages.coerceIn(1, 20)
        var firstBody: String? = null
        for (p in 1..pages) {
            val pageCtx = ctx + infoVars + mapOf("page" to (p - 1).toString(), "page1" to p.toString())
            val body = runCatching { net.fetchWithRetry(s, pageCtx) }.getOrElse { e ->
                if (p == 1) throw e
                YLog.w(log, "$id 展开 ${spec.kind} 第 $p 页失败：${e.message}")
                break
            }
            if (p == 1) firstBody = body
            val got = filterRows(rowsIn(body, s), s).mapNotNull { mapSong(it, s, pageCtx) }
            if (got.isEmpty()) {
                if (p > 1) YLog.i(log, "$id 展开 ${spec.kind} 第 $p 页没有曲目，提前收")
                break
            }
            got.forEach { songs.putIfAbsent(it.id, it) }
            if (got.size < 10 && p < pages) break   // 这一页都不满，后面更不会有
        }

        if (songs.isEmpty() && d.meta.isEmpty()) return null
        val root = infoRoot ?: firstBody?.let { b ->
            runCatching { AppJson.parseToJsonElement(b) }.getOrNull()
        }
        fun meta(key: String): String? = d.meta[key]?.let { p ->
            // `text:` 开头是写死的说明（如「接口只给首屏 10 集」），不当路径查
            if (p.startsWith("text:")) p.removePrefix("text:")
            else root?.let { JsonPath.text(it, p) }?.let(::absUrl)
        }
        val list = songs.values.toList()
        return AlbumDetail(
            id = albumId,
            name = meta("name") ?: "",
            coverUrl = meta("cover"),
            artist = meta("artist").orEmpty(),
            sourceId = id,
            kind = spec.kind,
            description = meta("description").orEmpty(),
            totalCount = meta("total")?.toLongOrNull() ?: list.size.toLong(),
            songs = list,
            note = meta("note").orEmpty(),
        )
    }

    /**
     * 容器封面补协议：喜马拉雅的 `mainInfo.cover` 是 `//imagev2.xmcdn.com/…`（协议相对）。
     *
     * `meta` 只能写「路径 → 值」，没有 prefix/replace 那一套，而封面不带协议在界面上就是一张白图。
     * 只对 `//` 开头这一种畸形补，其它原样返回，不会把已经完整的地址拼坏。
     */
    private fun absUrl(v: String): String = if (v.startsWith("//")) "https:$v" else v

    private fun rowsIn(body: String, s: SearchConfig): List<DeclText.Row> = DeclText.rowsIn(body, s, id)

    private fun filterRows(rows: List<DeclText.Row>, s: SearchConfig): List<DeclText.Row> =
        DeclText.filterRows(rows, s, id)

    private fun fieldOf(row: DeclText.Row, s: SearchConfig, key: String): String? =
        DeclText.fieldOf(row, s, key, id)

    private fun mapSong(row: DeclText.Row, s: SearchConfig, ctx: Map<String, String> = emptyMap()): Song? =
        DeclText.mapSong(row, s, id, ctx)
}
