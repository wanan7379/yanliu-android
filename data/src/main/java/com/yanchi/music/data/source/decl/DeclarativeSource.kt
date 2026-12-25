package com.yanchi.music.data.source.decl

import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.bridge.HiddenWeb
import com.yanchi.music.core.bridge.WebIdentity
import com.yanchi.music.core.crypto.MiguCrypto
import com.yanchi.music.core.crypto.WbiSign
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.HttpSource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 用一份 [SourceConfig] 跑起来的通用源。它不知道酷我和 xmfwav 有什么区别，
 * 只知道「取一页、切成一堆 row、按规则取值」。
 *
 * 三种 row 来源对应三种站点形态：
 * - [Row.Json]  JSON 数组里的一个元素
 * - [Row.Regex] 整页正则的一个 match（老站点基本都是这个）
 * - [Row.Dom]   jsoup 选中的一个元素
 *
 * 三件事它必须自己扛，配置表达不了的：
 * 1) **变量**：`${page}` `${page1}` `${offset}` `${keyword}` `${songId}` `${extra}`，
 *    外加 `vars` 里声明的 `md5uuid` / `uuid` / `rand:a-b`。
 * 2) **音质降级链**：按 [Quality.rank] 跳过比偏好更高的档，再一档一档往下试。
 * 3) **失败分层**：仍走 [Fails]，和手写源落进同一套 UI 文案。
 *
 * 变量缺失直接抛 [FailKind.Schema]——宁可让配置错误在日志里立刻现形，
 * 也不发一个 `${br}` 还留在 URL 里的畸形请求。
 */
class DeclarativeSource(private val cfg: SourceConfig) : HttpSource() {

    override val id = cfg.id
    override val displayName = cfg.displayName
    override val spec = cfg.spec()

    /** 这个源要借哪个源的登录态（夸克分享站是 `"quark"`）；null = 自己站内账号，或真的免登录 */
    val needsLoginSourceId: String? get() = cfg.requiresLogin
    override val kinds = cfg.kinds

    override fun supportedQualities(): List<Quality> = cfg.qualities

    /**
     * 搜索列表不带时长时补一次（蜻蜓、咪咕）。
     * 拿不到就 null，界面那一列继续 `--:--`，不编一个数字出来。
     */
    override suspend fun enrichDuration(song: Song): Long? = io {
        val e = cfg.enrich ?: return@io null
        if (song.durationMs > 0L) return@io song.durationMs
        val ctx = vars() + songVars(song)
        val base = fill(e.url, ctx)
        val url = if (e.params.isEmpty()) base else base +
            (if (base.contains('?')) "&" else "?") +
            e.params.entries.joinToString("&") {
                "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(fill(it.value, ctx), "UTF-8")}"
            }
        val resp = runCatching { fetchWith(Http.client, url, e.headers, null) }.getOrElse { ex ->
            YLog.w(LOG, "$id 补时长失败（${song.title}）：${ex.message}")
            return@io null
        }
        if (!resp.ok) {
            YLog.w(LOG, "$id 补时长 HTTP ${resp.code}（${song.title}）")
            return@io null
        }
        val root = runCatching { AppJson.parseToJsonElement(resp.body) }.getOrNull() ?: return@io null
        val raw = JsonPath.text(root, e.durationPath)?.trim()?.toDoubleOrNull() ?: return@io null
        val ms = if (e.unit.equals("ms", true)) raw else raw * 1000.0
        ms.toLong().takeIf { it > 0 }
    }

    /**
     * 歌词：配置里给了 `lyric` 段就走两步（找候选 → 下 LRC），没给就是没有歌词。
     *
     * 全程吞异常返回 null：歌词拿不到不该让播放页报错，和手写源的 `runCatching` 一致。
     */
    override suspend fun lyric(song: Song): String? = io {
        val l = cfg.lyric ?: return@io null
        ensureBoot()
        runCatching {
            val base = vars() + songVars(song)
            // 第一步可选：省略时直接拿曲目变量去下 LRC（5sing 的 newget 就是这样一条请求搞定）
            val ctx2 = l.searchUrl?.let { su ->
                val found = call(su, "GET", l.searchParams, l.searchHeaders, true, base)
                val root = AppJson.parseToJsonElement(found)
                val node = l.listPath?.let { JsonPath.pick(root, it) } ?: root
                val id = JsonPath.text(node, l.idPath) ?: return@runCatching null
                val key = JsonPath.text(node, l.keyPath).orEmpty()
                base + mapOf("id" to id, "key" to key)
            } ?: base
            // 有 body 就是 POST：音乐库的歌词是 `types=lyric…` 表单问出来的，没有 GET 这条路
            val got = call(
                l.downloadUrl,
                if (l.downloadBody.isEmpty()) "GET" else "POST",
                l.downloadParams, l.downloadHeaders, true, ctx2,
                body = l.downloadBody, contentType = l.downloadContentType,
            )
            // contentPath 留空 = 整串 body 就是歌词（直接给 .lrc 地址那种）；
            // 否则按路径从 JSON 里抠（`data.dynamicWords`），抠不到就认作没有歌词。
            val rawText = when {
                // 歌词就摆在详情页的某个 div 里（歌曲宝 / 放屁网），按选择器抠出来
                l.downloadSelector != null -> selectText(got, l.downloadSelector) ?: return@runCatching null
                l.contentPath.isBlank() -> got
                else -> JsonPath.text(AppJson.parseToJsonElement(got), l.contentPath)
                    ?: return@runCatching null
            }

            val text = if (l.base64) {
                // 用 JDK 的 Base64 而不是 android.util：后者在 JVM 单测里是 Stub，直接抛
                String(java.util.Base64.getMimeDecoder().decode(rawText), Charsets.UTF_8)
            } else rawText
            if (!text.contains(l.mustContain)) {
                // 拿到了东西但不是歌词（登录页 HTML、错误 JSON）：说清楚是哪一种，别默默返回 null
                YLog.w(LOG, "$id 歌词不含 ${l.mustContain}（${song.title}）：${text.take(60).replace("\n", " ")}")
                return@runCatching null
            }
            text
        }.onFailure {
            // 歌词失败不打扰用户，但必须留痕：以前这里连日志都没有，
            // 「10 首全 null」只能靠猜是站点拒了、路径写错了还是 mustContain 没命中
            YLog.w(LOG, "$id 歌词取不到（${song.title}）：${it.message}")
        }.getOrNull()
    }

    // ---------------- 源级引导 ----------------

    private val bootLock = Mutex()

    /** `boot` 取到的值；null = 还没跑过（也用于「本来就没有 boot 段」） */
    @Volatile
    private var bootVars: Map<String, String>? = null

    /** 要拼进每个请求的 Cookie（已含 `名=值`） */
    @Volatile
    private var bootCookie: String? = null

    /** boot 里声明成请求头的那几个值（`{ "X-Token": "sess" }`），和 bootCookie 一样只注入一次 */
    private var bootHeaders: Map<String, String> = emptyMap()

    /**
     * 第一次联网前把 `boot` 跑一遍，只跑一次。
     *
     * 煎饼搜这类站：首页是壳页，真正的 Cookie 由页面 JS 写进 document.cookie，
     * 不先取一次，后面每个请求都只能拿到那 494 字节。
     */
    private suspend fun ensureBoot() {
        val b = cfg.boot ?: return
        if (bootVars != null) return
        bootLock.withLock {
            if (bootVars != null) return
            val st = b.step
            val ms = System.currentTimeMillis()
            val ctx = LinkedHashMap<String, String>().apply {
                put("ms", ms.toString())
                put("now", (ms / 1000).toString())
                put("nowSec", (ms / 1000).toString())
                putAll(stable)
            }
            val body = runCatching {
                call(
                    st.url, st.method, st.params, st.headers, st.raw, ctx,
                    sign = st.sign, body = st.body, contentType = st.contentType,
                )
            }.getOrElse { e ->
                // 引导失败不要写进 bootVars：下一次进源还能再试一遍
                YLog.w(LOG, "$id 引导失败：${e.message}")
                return
            }
            val got = st.take.mapValues { (_, r) -> extractFrom(body, r).orEmpty() }
            bootVars = got
            b.cookie?.let { name ->
                got[name]?.takeIf { it.isNotBlank() }?.let { bootCookie = it }
            }
            if (b.header.isNotEmpty()) {
                bootHeaders = b.header.mapNotNull { (hName, key) ->
                    got[key]?.takeIf { it.isNotBlank() }?.let { hName to it }
                }.toMap()
            }
            YLog.i(LOG, "$id 引导完成：${got.entries.joinToString(",") { "${it.key}=${it.value.take(24)}" }}")
        }
    }

    private val stable: Map<String, String> by lazy {
        cfg.vars
            .filterValues { !it.startsWith("rand:") }
            .mapValues { (_, v) -> generate(v) }
    }

    // ---------------- 搜索 ----------------

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = io {
        ensureBoot()
        val s = cfg.search

        // 返回 null 表示「这个状态码点过名要退避重试」，不是搜索失败
        var lastRetryCode = 0
        suspend fun attempt(
            word: String,
            params: Map<String, String>,
            bodyMap: Map<String, String>,
        ): List<Song>? {
            val ctx = vars() + mapOf(
                "keyword" to word,
                "page" to page.toString(),
                "page1" to (page + 1).toString(),
                "offset" to (page * size).toString(),
                "size" to size.toString(),
            )

            val resp = callRaw(
                s.url, s.method, params, s.headers, s.raw, ctx, s.sign, bodyMap, s.contentType,
                via = s.via,
            )
            // 「搜不到」被站点写成 404 时按空结果处理，别让列表页弹出红色的接口故障
            if (!resp.ok) {
                if (resp.code in s.emptyOn) {
                    YLog.i(LOG, "$id 搜索无结果（HTTP ${resp.code}）：$word")
                    return emptyList()
                }
                // QQ 音乐这类「连打几次就 500」的风控，等一会儿再来比立刻把这行标红更有用
                if (resp.code in s.retryOn) {
                    lastRetryCode = resp.code
                    return null
                }
                throw Fails.http(id, resp.code, resp.body)
            }
            val body = resp.body
            if (body.isBlank()) throw Fails.schema("$id 返回了空 body")

            val rows = filterRows(rowsIn(body, s), s)
            val songs = rows.mapNotNull { mapSong(it, s, ctx) }
            val limit = s.limit?.let { fill(it, ctx).toIntOrNull() }
            return if (limit != null && limit > 0) songs.take(limit) else songs
        }

        suspend fun once(
            word: String,
            params: Map<String, String> = s.params,
            bodyMap: Map<String, String> = s.body,
        ): List<Song> {
            if (s.retryOn.isEmpty()) return attempt(word, params, bodyMap).orEmpty()
            var last = 0
            repeat(s.retryTimes.coerceIn(1, 5)) { i ->
                val got = attempt(word, params, bodyMap)
                if (got != null) return got
                last++
                if (i < s.retryTimes - 1) {
                    YLog.w(LOG, "$id 搜索命中退避码，${s.retryDelayMs}ms 后重试（第 ${i + 1} 次）")
                    delay(s.retryDelayMs)
                }
            }
            // 退避完还是被拒就照实报错：伪装成「没搜到」会让用户以为这歌没版权
            YLog.w(LOG, "$id 搜索退避 $last 次仍被拒（HTTP $lastRetryCode）")
            throw Fails.http(id, lastRetryCode, "退避 $last 次仍被拒")
        }

        var out = once(keyword)
        // 整串搜不到就用第一个词再搜一次（乐多多这种整串匹配的站），多打一次请求换命中率
        if (out.isEmpty() && s.retryFirstWord && keyword.contains(' ')) {
            val head = keyword.substringBefore(' ').trim()
            if (head.isNotEmpty()) out = once(head)
        }
        // 补搜：煎饼搜只给网易云一家的结果，条数太少就再把 QQ 那一路问一遍，合并去重
        for (fb in s.fallbacks) {
            if (fb.min != null && out.size >= fb.min) continue
            val more = runCatching { once(keyword, s.params + fb.params, s.body + fb.body) }
                .getOrElse { e ->
                    YLog.w(LOG, "$id 补搜失败：${e.message}")
                    emptyList()
                }
            if (more.isNotEmpty()) {
                val before = out.size
                out = (out + more).distinctBy { it.id }
                YLog.i(LOG, "$id 补搜 ${fb.params + fb.body} -> 多 ${out.size - before} 条")
            }
        }
        out
    }

    /** 把响应体切成一行一行（json 路径 / 正则块 / dom 选择器），search 和 albums 共用 */
    private fun rowsIn(body: String, s: SearchConfig): List<Row> = when {
        s.listPath != null -> {
            val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(body) }
            val arr = JsonPath.pick(root, s.listPath) as? JsonArray ?: emptyList()
            arr.map { Row.Json(it) }
        }
        s.regexItems != null -> regexRows(body, s)
        s.domItems != null -> Jsoup.parse(body).select(s.domItems).map { Row.Dom(it) }
        else -> emptyList()
    }

    /**
     * 配置了 `filter` 就按那条规则筛行。
     *
     * 只对 json 行生效：正则行和 dom 行没有路径可查，原样放行（那种站本来也不会混排）。
     * 筛完一条不剩时打一行日志——这通常是规则写窄了，而不是站点真空了。
     */
    private fun filterRows(rows: List<Row>, s: SearchConfig): List<Row> {
        val f = s.filter ?: return rows
        val kept = rows.filter { row ->
            val json = (row as? Row.Json)?.el ?: return@filter true
            f.accept(JsonPath.text(json, f.path))
        }
        if (kept.size != rows.size) YLog.i(LOG, "$id 过滤 ${f.path} -> ${kept.size}/${rows.size} 条")
        if (kept.isEmpty() && rows.isNotEmpty()) {
            YLog.w(LOG, "$id 过滤后一条不剩（${f.path} 的取值可能变了）")
        }
        return kept
    }

    /** 按字段名取一个值：`rawOf` 取原始串，再用该字段的规则加工（`mapSong` 也走这条） */
    private fun fieldOf(row: Row, s: SearchConfig, key: String): String? =
        s.fields[key]?.let { r -> r.fixed ?: rawOf(row, r)?.let { clean(it, r) } ?: r.default }

    private fun regexRows(body: String, s: SearchConfig): List<Row> {
        val opts = buildSet {
            if (s.regexDotall) add(RegexOption.DOT_MATCHES_ALL)
            if (s.regexMultiLine) add(RegexOption.MULTILINE)
        }
        val re = runCatching { Regex(s.regexItems!!, opts) }
            .getOrElse { throw Fails.schema("$id 的 regex.items 写错了：${it.message}") }
        return re.findAll(body).map { Row.Regex(it) }.toList()
    }

    // ---------------- 专辑 / 主播 / 频道（多类型）----------------

    /**
     * 这一类内容的卡。配置里 `albums.RADIO.card` 就是一套缩小的 search：
     * `id` 当卡片 id、`title` 当名字、`cover`/`artist`/`size` 选填。
     */
    override suspend fun albumCards(kind: MediaKind, keyword: String, size: Int): List<AlbumHit> = io {
        val spec = cfg.albums[kind.name] ?: return@io emptyList()
        cardsOf(spec, keyword, size)
    }

    /**
     * 换一批：没有榜单接口的站靠一组热词轮流搜（荔枝的 12 个词以前写死在代码里）。
     * `page` 决定用哪一批词，`perPage` 决定一批几个，结果按 id 去重合并。
     */
    override suspend fun albumFeed(kind: MediaKind, page: Int, size: Int): List<AlbumHit> = io {
        val spec = cfg.albums[kind.name] ?: return@io emptyList()
        val feed = cfg.feeds[kind.name] ?: return@io cardsOf(spec, "", size)
        val words = feed.words
        if (words.isEmpty()) return@io emptyList()
        val per = feed.perPage.coerceIn(1, words.size)
        val idx = (page * per) % words.size
        val batch = (0 until per).map { words[(idx + it) % words.size] }
        val out = LinkedHashMap<String, AlbumHit>()
        batch.forEach { w -> cardsOf(spec, w, size).forEach { out.putIfAbsent(it.id, it) } }
        YLog.i(LOG, "$id ${kind.name} 换一批 page=$page 词=${batch.joinToString("/")} -> ${out.size} 个")
        out.values.toList()
    }

    private suspend fun cardsOf(spec: AlbumSpec, keyword: String, size: Int): List<AlbumHit> {
        val s = spec.card
        val ctx = ctxFor(keyword, 0, size)
        return runCatching {
            val body = fetchWithRetry(s, ctx)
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
            YLog.w(LOG, "$id 取 ${spec.kind} 卡失败：${it.message}")
        }.getOrDefault(emptyList())
    }

    /**
     * 展开这张卡。`albumDetail(id)` 只有一个 id、没有 kind，所以按 `albums` 的书写顺序逐个试，
     * 第一个能给回来的算数（一个源同时有听书和电台时，两边的 id 形状不会撞）。
     */
    override suspend fun albumDetail(albumId: String): AlbumDetail? = io {
        for ((_, spec) in cfg.albums) {
            val d = spec.detail ?: continue
            val got = runCatching { detailOf(d, spec, albumId) }.getOrElse { e ->
                YLog.w(LOG, "$id 展开 ${spec.kind} $albumId 失败：${e.message}")
                null
            }
            if (got != null) return@io got
        }
        null
    }

    private suspend fun detailOf(d: AlbumDetailSpec, spec: AlbumSpec, albumId: String): AlbumDetail? {
        val s = d.songs
        val ctx = vars() + mapOf(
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
            runCatching { fetchWithRetry(i, ctx) }.getOrElse { e ->
                YLog.w(LOG, "$id 展开 ${spec.kind} 取容器信息失败：${e.message}")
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
            val body = runCatching { fetchWithRetry(s, pageCtx) }.getOrElse { e ->
                if (p == 1) throw e
                YLog.w(LOG, "$id 展开 ${spec.kind} 第 $p 页失败：${e.message}")
                break
            }
            if (p == 1) firstBody = body
            val got = filterRows(rowsIn(body, s), s).mapNotNull { mapSong(it, s, pageCtx) }
            if (got.isEmpty()) {
                if (p > 1) YLog.i(LOG, "$id 展开 ${spec.kind} 第 $p 页没有曲目，提前收")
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
            else root?.let { JsonPath.text(it, p) }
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

    /** 搜索 / 卡片共用的上下文变量 */
    private fun ctxFor(word: String, page: Int, size: Int): Map<String, String> = vars() + mapOf(
        "keyword" to word,
        "page" to page.toString(),
        "page1" to (page + 1).toString(),
        "offset" to (page * size).toString(),
        "size" to size.toString(),
    )

    private fun mapSong(row: Row, s: SearchConfig, ctx: Map<String, String> = emptyMap()): Song? {
        val f = s.fields

        fun value(key: String): String? {
            val rule = f[key] ?: return null
            // `fixed` 也填模板：蜻蜓的节目行里没有频道名/封面，那两个值在频道详情那份响应里，
            // 靠 `${info.name}` / `${info.cover}` 引进来
            rule.fixed?.let { fx ->
                // 填完模板照样过一遍加工（`${info.cover}` 还得 http→https、去 `!200` 尾巴）
                val v = fillSoft(fx, ctx)
                return clean(v, rule) ?: v
            }
            val raw = rawOf(row, rule) ?: return rule.default
            return clean(raw, rule) ?: rule.default
        }

        val rid = value("id") ?: return null
        val title = value("title") ?: return null

        // 其余声明了 required 的字段也必须拿得到
        for ((k, r) in f) {
            if (r.required && k != "id" && k != "title" && value(k) == null) return null
        }

        val durRule = f["duration"]
        val dur = durRule?.let { r -> value("duration")?.let { toMillis(it, r.unit) } } ?: 0L

        var cover = value("cover")
        if (cover != null && !cover.startsWith("http")) {
            cover = s.coverBase?.takeIf { it.isNotBlank() }
                ?.let { it.trimEnd('/') + "/" + cover.trimStart('/') }
        }

        // extra 结构化：配置里给了 extraFields 就把这几条路径拼成 JSON，否则沿用单串 value("extra")
        val extra = if (s.extraFields.isNotEmpty()) {
            val obj = s.extraFields.mapValues { (_, r) ->
                r.fixed?.let { fillSoft(it, ctx) }
                    ?: rawOf(row, r)?.let { clean(it, r) }.orEmpty()
            }
            buildString {
                append('{')
                obj.entries.forEachIndexed { i, (k, v) ->
                    if (i > 0) append(',')
                    append('"').append(k).append("\":\"").append(v.replace("\\", "\\\\").replace("\"", "\\\"")).append('"')
                }
                append('}')
            }
        } else {
            value("extra").orEmpty()
        }

        val paidRaw = value("paid")

        return Song(
            id = rid,
            sourceId = id,
            title = title,
            artist = value("artist").orEmpty(),
            album = value("album").orEmpty(),
            coverUrl = cover,
            durationMs = dur,
            extra = extra,
            paid = paidRaw == "1" || paidRaw.equals("true", ignoreCase = true),
        )
    }

    private fun rawOf(row: Row, r: FieldRule): String? = when (row) {
        is Row.Json -> jsonValue(row.el, r)

        is Row.Regex -> {
            val g = r.group
            if (g != null) row.m.groupValues.getOrNull(g) else row.m.value
        }

        is Row.Dom -> {
            val scope = if (r.selector != null) row.el.selectFirst(r.selector) ?: return null else row.el
            if (r.attr != null) scope.attr(r.attr) else scope.text()
        }
    }

    /** 只给 `extraFields` 用：json 行按路径取一个标量；非 json 行一律 null */
    private fun jsonText(row: Row, path: String): String? =
        (row as? Row.Json)?.let { JsonPath.text(it.el, path) }

    /** JSON 行取值：带 `join` 就让 `[*]` 整列拼起来（千千的「周杰伦、方文山」），否则按原样取第一个命中 */
    private fun jsonValue(el: JsonElement, r: FieldRule): String? {
        if (r.join.isEmpty()) return JsonPath.text(el, r.path)
        for (p in r.path?.split('|').orEmpty()) {
            val seg = p.trim()
            if (seg.isEmpty()) continue
            when (val v = JsonPath.pick(el, seg)) {
                null -> continue
                is JsonArray -> {
                    val parts = v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    if (parts.isNotEmpty()) return parts.joinToString(r.join)
                }
                else -> JsonPath.text(el, seg)?.let { return it }
            }
        }
        return null
    }

    /** 取到原始串之后的加工管道：pattern → stripTags → 实体 → before → replace → trim → prefix */
    private fun clean(raw: String, r: FieldRule): String? {
        var s = raw

        r.pattern?.let { p ->
            s = runCatching { Regex(p).find(s)?.groupValues?.getOrNull(1) }
                .getOrNull() ?: return null
        }
        return polish(s, r)
    }

    /** [clean] 的后半段：标签、实体、截断、替换、解码、trim、前缀。step 的取值也走这一套 */
    private fun polish(raw: String, r: FieldRule): String? {
        var s = raw
        if (r.stripTags) s = s.replace(TAG, "")
        if (s.contains('&')) s = s.replace(AMP, "&").replace(QUOT, "\"").replace(APOS, "'").replace(NBSP, " ")
        r.before?.let { b -> s = s.substringBefore(b) }
        r.replace.forEach { (from, to) -> s = s.replace(from, to) }
        // 字段级解码放在 replace 之后：站点先把 '#'/'%' 换进 base64 串里躲扫描，
        // 换字用 `replace` 表达，这里只管解（歌曲客 / 歌曲海的 window.mp3_extra_url）
        r.decode?.let { d -> s = decodeField(s, d) ?: return null }
        r.thenPattern?.let { p ->
            s = runCatching { Regex(p).find(s)?.groupValues?.getOrNull(1) }.getOrNull() ?: return null
        }
        if (r.trim) s = s.trim()
        if (s.isEmpty()) return null
        return r.prefix + s + r.suffix
    }

    /**
     * 从一整段响应里按 [FieldRule] 取一个值——`search` 的字段规则借给「前置请求 / 歌词」用。
     *
     * 三种入口都认：`pattern` 正则分组、`selector` jsoup、`path` JSON。
     * `thenPath` 是第二层：上一段结果是 JSON 文本（`window.appData = JSON.parse('…')` 那种），
     * 先把 `\u0022` 还原成引号，再按路径进去。
     */
    private fun extractFrom(body: String, r: FieldRule): String? {
        val raw = when {
            r.fixed != null -> return polish(r.fixed, r)
            r.pattern != null -> runCatching {
                Regex(r.pattern, RegexOption.DOT_MATCHES_ALL)
                    .find(body)?.groupValues?.getOrNull(r.group ?: 1)
            }.getOrNull()
            r.selector != null -> runCatching {
                Jsoup.parse(body).selectFirst(r.selector!!)?.let { el ->
                    if (r.attr != null) el.attr(r.attr!!) else el.text()
                }
            }.getOrNull()
            r.path != null -> runCatching {
                JsonPath.text(AppJson.parseToJsonElement(body), r.path)
            }.getOrNull()
            else -> null
        } ?: return r.default

        // `selector` 取了属性之后还想再抠一段（夸克分享链接：`data-url` 里只要 `/s/xxx` 的 pwd_id）。
        // 两个都写时先按 selector 取属性，再把 pattern 作用在属性值上。
        val scoped = if (r.selector != null && r.pattern != null) {
            runCatching {
                Regex(r.pattern, RegexOption.DOT_MATCHES_ALL)
                    .find(raw)?.groupValues?.getOrNull(r.group ?: 1)
            }.getOrNull() ?: raw
        } else raw

        val value = r.thenPath?.let { p ->
            runCatching {
                val fixed = raw.replace("\\u0022", "\"")
                JsonPath.text(AppJson.parseToJsonElement(fixed), p)
            }.getOrNull()
        } ?: scoped
        return polish(value, r) ?: r.default
    }

    private fun toMillis(v: String, unit: String?): Long = when (unit ?: "sec") {
        "ms" -> v.toLongOrNull() ?: 0L
        "mmss" -> mmss(v)
        else -> ((v.toDoubleOrNull() ?: 0.0) * 1000).toLong()
    }

    /** "03:45" / "1:02:06" / "225" → 毫秒 */
    private fun mmss(v: String): Long {
        val parts = v.trim().split(':')
        if (parts.size < 2) return ((parts.firstOrNull()?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
        val h = if (parts.size >= 3) parts[0].toLongOrNull() ?: 0L else 0L
        val m = (if (parts.size >= 3) parts[1] else parts[0]).toLongOrNull() ?: 0L
        val sec = (if (parts.size >= 3) parts[2] else parts[1]).toDoubleOrNull() ?: 0.0
        return (h * 3600 + m * 60) * 1000 + (sec * 1000).toLong()
    }

    // ---------------- 取流 ----------------

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = io {
        val s = cfg.stream ?: return@io null
        ensureBoot()
        val seed = vars() + songVars(song)

        // 直播：界面造的 `live:<频率 id>`，地址是固定模板，没有节目接口可查
        s.live?.let { live ->
            if (song.extra.startsWith(live.prefix)) {
                val url = fill(live.url, seed)
                YLog.i(LOG, "$id 直播 ${song.extra} -> $url")
                return@io StreamInfo(
                    url = url,
                    quality = live.quality,
                    sizeBytes = 0L,
                    format = live.format,
                    headers = live.headers.ifEmpty { s.playHeaders },
                )
            }
        }
        // 前置请求（歌曲宝：详情页里才有 play_id），失败就当这首歌取不到
        val prep = if (s.prepare == null) emptyMap() else {
            runCatching { runStep(s.prepare, seed) }.getOrElse { e ->
                YLog.w(LOG, "$id 前置请求失败（${song.title}）：${e.message}")
                return@io null
            }
        }
        val base = seed + prep

        // 0) flow：多步带状态的流程（夸克转存六步）。中间值靠步骤名进 ctx，最后一步给直链
        if (s.flow.isNotEmpty()) {
            // 流程里任何一步失败都当「这首取不到」：最常见的是没登录网盘（401 require login），
            // 抛到播放器会变成红色故障条，其实只是要用户去内容源登录一下
            val (direct, _) = runCatching { runFlow(s.flow, base, s.urlPath, s.headers) }
                .getOrElse { e ->
                    YLog.w(LOG, "$id 取流流程中断（${song.title}）：${e.message}")
                    return@io null
                }
            if (direct.isBlank() || !direct.startsWith("http")) {
                YLog.w(LOG, "$id 流程走完没拿到直链：${direct.take(60)}")
                return@io null
            }
            YLog.i(LOG, "$id 流程直链 ${song.title} -> ${direct.take(80)}…")
            val fmt = if (s.formatFromUrl) formatOf(direct, s.format) else s.format
            return@io StreamInfo(
                url = direct,
                quality = if (s.qualityFromUrl) qualityOfUrl(direct, s.quality) else s.quality,
                sizeBytes = 0L,
                format = fmt,
                headers = playHeadersOf(s.playHeaders, s.playHeadersOff, direct, base),
            )
        }

        // 1) direct：不发请求，直接按模板拼（Audius 那种 /tracks/{id}/stream）
        s.direct?.let { tpl ->
            val url = fill(tpl, base)
            val hs = s.headers.mapValues { (_, v) -> fill(v, base) }
            // 真探活：地址能不能连，连不上就当这个源没有；不然播放器会拿到一条死链自己转圈
            if (s.probe && !alive(url, hs, s.raw)) {
                YLog.w(LOG, "$id 直链探活失败：${url.take(80)}")
                return@io null
            }
            return@io StreamInfo(
                url = url,
                quality = s.quality,
                sizeBytes = 0L,
                format = if (s.formatFromUrl) formatOf(url, s.format) else s.format,
                headers = hs,
            )
        }

        val tpl = s.url ?: throw Fails.schema("$id 的 stream 既没有 direct 也没有 url")

        // 2) tiers / 单档：一档一档往下试
        val tiers = s.tiers.ifEmpty { listOf(Tier(emptyMap(), s.quality, s.format)) }

        for (tier in orderedTiers(tiers, preferred, s.tryAllTiers)) {
            val tierVals = tier.params.mapValues { (_, v) -> fill(v, base) }
            // 某个档的参数是空的，就别发这次请求：酷狗没有 SQ 哈希时 request 里 hash= 空，
            // 打过去只会拿一个 error，白等一次超时
            val missing = tierVals.filterValues { it.isBlank() }.keys
            if (missing.isNotEmpty()) {
                YLog.i(LOG, "$id 跳过 ${tier.quality} 档：${missing.joinToString(",")} 为空")
                continue
            }
            val combined = base + tierVals
            // 档位自带的键如果 `stream.params` 里没声明，只放进 ctx 是不会出现在 query 上的
            // （`callRaw` 只遍历 `params` 的键）。酷狗的 hash 本来就在 params 里，所以以前没暴露；
            // 咪咕的 resourceType / toneFlag 只在档位上，漏了就会收到「must not be blank」。
            val tierParams = s.params + tierVals.filterKeys { it !in s.params }

            // 3) follow：这个源不发 JSON，它回 302；要的是跳出去之后的那个地址（煎饼搜 api.php）
            if (s.follow) {
                val resp = runCatching {
                    // 带 Range：跟着 302 过去以后别把整首歌拉下来，只要头两个字节
                    callRaw(
                        tpl, s.method, tierParams, s.headers + ("Range" to "bytes=0-1"),
                        s.raw, combined, s.sign, s.body, s.contentType,
                    )
                }.getOrElse { e ->
                    YLog.w(LOG, "$id 取流跳转失败，降一档：${e.message}")
                    null
                } ?: continue
                val end = resp.url.replace("http://", "https://")
                if (s.followNotHost != null && end.contains(s.followNotHost, ignoreCase = true)) {
                    YLog.w(LOG, "$id 没跳出 ${s.followNotHost}（HTTP ${resp.code}）：${end.take(80)}")
                    continue
                }
                if (!end.startsWith("http")) continue
                YLog.i(LOG, "$id 直链 ${song.title} -> ${end.take(80)}…")
                return@io StreamInfo(
                    url = end,
                    quality = tier.quality,
                    sizeBytes = 0L,
                    format = if (s.formatFromUrl) formatOf(end, s.format) else s.format,
                    headers = playHeadersOf(s.playHeaders, s.playHeadersOff, end, base),
                )
            }

            val body = runCatching {
                call(
                    tpl, s.method, tierParams, s.headers, s.raw, combined, probe = s.probe, sign = s.sign,
                    body = s.body, contentType = s.contentType,
                )
            }
                .getOrElse { e ->
                    YLog.w(LOG, "$id 取流 ${tier.params} 失败，降一档：${e.message}")
                    null
                } ?: continue

            val url = when {
                s.match.isNotEmpty() -> {
                    // 多段就要每一段都命中：少一段拼出来的是残缺地址，宁可当失败
                    val parts = s.match.map { pat ->
                        runCatching { Regex(pat, RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.getOrNull(1) }
                            .getOrNull()?.takeIf { it.isNotBlank() }
                    }
                    if (parts.any { it == null }) null else parts.joinToString(s.join)
                }
                (tier.urlPath ?: s.urlPath) != null -> runCatching {
                    JsonPath.text(AppJson.parseToJsonElement(body), tier.urlPath ?: s.urlPath!!)
                }.getOrNull()
                else -> null
            }

            var finalUrl = url
            s.replace.forEach { (from, to) -> finalUrl = finalUrl?.replace(from, to) }
            if (finalUrl.isNullOrBlank() || !finalUrl.startsWith("http")) {
                // 以前这里直接 continue，静默降档：接口改了、解密没生效、路径写错，
                // 表现都是「取流全 null 且一条日志都没有」，只能靠猜。留一句，带上前 120 字符的响应。
                YLog.w(LOG, "$id 第 ${tier.quality} 档没取到直链（urlPath=${tier.urlPath ?: s.urlPath}）：${body.take(120)}")
                continue
            }

            val playHs = playHeadersOf(s.playHeaders, s.playHeadersOff, finalUrl, base)
            // POST 端点发 `Range: bytes=0-0` 是错语义（它会真的建资源/扣配额），只对 GET 探活
            if (s.probe && s.method == "GET" && !alive(finalUrl, playHs, s.raw)) {
                YLog.w(LOG, "$id 第 ${tier.quality} 档直链探活失败，降一档：${finalUrl.take(80)}")
                continue
            }

            // 响应里的元数据：酷狗同一首可能只回 128k，硬标无损就是骗自己的进度条
            val resp = runCatching { AppJson.parseToJsonElement(body) }.getOrNull()
            fun fromResp(p: String?): String? = p?.let { resp?.let { r -> JsonPath.text(r, it) } }

            val realQuality = s.qualityBy.firstOrNull { r ->
                if (r.equals != null) fromResp(r.path)?.equals(r.equals, ignoreCase = true) == true
                else if (r.contains != null) fromResp(r.path)?.contains(r.contains, ignoreCase = true) == true
                else if (r.min != null) {
                    val raw = fromResp(r.path)
                    (raw?.toLongOrNull() ?: raw?.toDoubleOrNull()?.toLong() ?: -1L) >= r.min
                } else false
            }?.quality ?: tier.quality

            val realFormat = fromResp(tier.formatFrom ?: s.formatFrom)
                ?: if (s.formatFromUrl) formatOf(finalUrl, tier.format) else tier.format
            val sizePath = tier.sizeFrom ?: s.sizeFrom
            val realSize = sizeBytesOf(fromResp(sizePath))

            return@io StreamInfo(
                url = finalUrl,
                quality = realQuality,
                sizeBytes = realSize,
                format = realFormat,
                // 播放时的头必须带上：htqyy 的 CDN 没 Referer 直接 403
                headers = playHs,
            )
        }
        null
    }

    /**
     * 探活：只问「这个地址能不能连」，不把整首读进内存。
     *
     * 用 `Range: bytes=0-0` 要一个字节：CDN 回 206 就说明可播；不支持 Range 的回 200 也算活；
     * 回 416（区间不合法）同样是「地址存在」。404/403 一律算死。
     * 网络异常吞掉返回 false——探活失败不该让整条降级链抛异常。
     */
    /**
     * 跑一次「先问一句」的请求，把取到的值加上 `p.` 前缀返回。
     *
     * 前缀是为了和 `extra` / 内建变量分开：`${p.playId}` 一眼能看出它来自前置请求，
     * 也不会和某个源自己的 `vars` 撞名。
     */
    private suspend fun runStep(st: StepSpec, ctx: Map<String, String>): Map<String, String> {
        val body = call(
            st.url, st.method, st.params, st.headers, st.raw, ctx,
            sign = st.sign, body = st.body, contentType = st.contentType, bodyJson = st.bodyJson,
        )
        // 空串也算取到了：`default: ""` 是「这个字段可能没有」的正经写法（荔枝的 trackUrl
        // 搜索时给了、主播页没给），丢掉会让后面那句 `${p.track}` 报「变量没定义」
        val got = st.take.mapNotNull { (k, r) ->
            extractFrom(body, r)?.let { k to it }
        }.toMap()
        // 少一个值，后面模板里那句 ${p.x} 就填不出来；在这里报清楚，比在 fill() 里报「变量没定义」好查
        val missing = st.take.keys - got.keys
        if (missing.isNotEmpty()) throw Fails.schema("$id 前置请求缺字段：${missing.joinToString(",")}")
        return got.mapKeys { "p.${it.key}" }
    }

    /**
     * 跑一串带状态的步骤，把每步 `take` 到的值累进 ctx 给后面用。
     *
     * 和 `prepare` 的区别：`prepare` 只有一步、结果前缀 `p.`；这里可以六步、每步有名字、
     * 还能轮询（夸克转存建任务后要等 `data.status == 2` 才拿得到 fid）。
     * 返回 (直链, 最终 ctx)；直链来自 `urlPath` 或最后一步唯一那个 take。
     */
    private suspend fun runFlow(
        steps: List<FlowStep>,
        seed: Map<String, String>,
        urlPath: String?,
        sharedHeaders: Map<String, String>,
    ): Pair<String, Map<String, String>> {
        var ctx = seed
        var lastBody = ""
        var lastTaken: Map<String, String> = emptyMap()

        for (step in steps) {
            val poll = step.poll
            val rounds = poll?.times?.coerceIn(1, 10) ?: 1
            // 一步可以带备选：黑山的 FLAC 通道（t=0）对少数歌不给链接，得退到 MP3（t=1）——那是换地址；
            // 5song 的下载接口地址固定，变的是 body 里的 `t`——那是换 body（`altBodies`）。
            // 两种候选统一成「(地址, body) 变体」，主变体取不到值就依次换，全试完才报错。
            val variants: List<Pair<String, String?>> = if (step.step.altBodies.isNotEmpty()) {
                step.step.altBodies.map { step.step.url to it }
            } else {
                (listOf(step.step.url) + step.step.alt).map { it to step.step.bodyJson }
            }
            var taken: Map<String, String> = emptyMap()
            var done = false
            var lastErr: Throwable? = null
            for ((ui, variant) in variants.withIndex()) {
                val (u, bodyJsonOfVariant) = variant
                try {
                    for (i in 0 until rounds) {
                        lastBody = call(
                            u, step.step.method, step.step.params,
                            // 一步没写 headers 就继承 stream.headers——夸克那六步同一套 UA/Referer，写六遍没意义
                            step.step.headers.ifEmpty { sharedHeaders },
                            step.step.raw, ctx, sign = step.step.sign, body = step.step.body,
                            contentType = step.step.contentType, bodyJson = bodyJsonOfVariant,
                            // 整串步骤共用一条 Cookie 罐：详情页 Set-Cookie 发给下一步
                            client = flowClient,
                        )
                        taken = step.step.take.mapNotNull { (k, r) ->
                            extractFrom(lastBody, r)?.takeIf { it.isNotBlank() }?.let { k to it }
                        }.toMap()
                        val missing = step.step.take.keys - taken.keys
                        if (missing.isNotEmpty()) {
                            throw Fails.schema("$id 流程 ${step.name} 缺字段：${missing.joinToString(",")}")
                        }
                        if (poll == null) { done = true; break }
                        val now = runCatching {
                            JsonPath.text(AppJson.parseToJsonElement(lastBody), poll.path)
                        }.getOrNull()
                        if (now == poll.until) { done = true; break }
                        if (i == rounds - 1) {
                            throw Fails.schema(
                                "$id 流程 ${step.name} 轮询 $rounds 次仍未到 ${poll.path}=${poll.until}（当前 $now）"
                            )
                        }
                        YLog.i(LOG, "$id 流程 ${step.name} 等 ${poll.path}=$now，${poll.delayMs}ms 后再问")
                        delay(poll.delayMs)
                    }
                    lastErr = null
                    break
                } catch (e: Throwable) {
                    lastErr = e
                    if (ui < variants.size - 1) {
                        YLog.i(LOG, "$id 流程 ${step.name} 主候选没成（${e.message}），换备选 ${u.take(60)}")
                    }
                }
            }
            lastErr?.let { throw it }
            if (!done) throw Fails.schema("$id 流程 ${step.name} 没跑完")
            ctx = ctx + taken
            lastTaken = taken
            YLog.i(LOG, "$id 流程 ${step.name} -> " + taken.entries.joinToString(" ") { "${it.key}=${it.value.take(28)}" })
        }

        val direct = when {
            urlPath != null -> extractFrom(lastBody, FieldRule(path = urlPath)).orEmpty()
            lastTaken.size == 1 -> lastTaken.values.first()
            else -> ""
        }
        return direct to ctx
    }

    /**
     * 从一段 HTML 里按选择器取纯文本（`a|b` 依次试，先命中的算）。
     *
     * `<br>` 换成换行再取文本：LRC 是按行解析的，整段挤成一行只有第一句会显示。
     */
    private fun selectText(html: String, selectors: String): String? {
        val doc = Jsoup.parse(html)
        for (sel in selectors.split('|')) {
            val el = doc.selectFirst(sel.trim()) ?: continue
            val text = Jsoup.parse(el.html().replace(BR, "\n")).body().wholeText()
                .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            if (text.isNotEmpty()) return text
        }
        return null
    }

    private suspend fun alive(url: String, headers: Map<String, String>, raw: Boolean): Boolean =
        runCatching {
            val code = fetch(url, headers + mapOf("Range" to "bytes=0-0"), raw).code
            code in 200..299 || code == 416
        }.getOrDefault(false)

    /**
     * 播放头：先按模板填好，再看最终直链的 host 有没有要在 [off] 里摘掉的键。
     *
     * 聚合站的直链会转到酷我 CDN，那边只认 UA；按源判会把另外几家的 Referer 一起摘掉，
     * 所以判据只能是地址本身。host 按「包含」匹配，写 `kuwo.cn` 就够。
     */
    private fun playHeadersOf(
        play: Map<String, String>,
        off: Map<String, List<String>>,
        url: String,
        ctx: Map<String, String>,
    ): Map<String, String> {
        val filled = play.mapValues { (_, v) -> fill(v, ctx) }
        if (off.isEmpty()) return filled
        val host = runCatching { url.toHttpUrlOrNull()?.host.orEmpty() }.getOrDefault("")
        if (host.isEmpty()) return filled
        val drop = off.entries.filter { host.contains(it.key, ignoreCase = true) }
            .flatMap { it.value }
        if (drop.isEmpty()) return filled
        return filled.filterKeys { k -> drop.none { it.equals(k, ignoreCase = true) } }
    }

    /**
     * 体积：数字就按字节，带单位的按单位换算（乐多多/米兔这类聚合站给的是 `8.01 MB` 这种人类可读串）。
     *
     * 认 K/M/G 与 KB/MB/GB，按 1024 进位——和安卓文件管理器显示的口径一致，别用 1000 骗自己。
     */
    private fun sizeBytesOf(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val t = text.trim()
        t.toLongOrNull()?.let { return it }
        t.toDoubleOrNull()?.let { return it.toLong() }
        val num = Regex("""(\d+(?:\.\d+)?)""").find(t)?.groupValues?.get(1)?.toDoubleOrNull() ?: return 0L
        val unit = Regex("""[A-Za-z]+""").find(t)?.value?.uppercase().orEmpty()
        val factor = when {
            unit.startsWith("G") || unit.startsWith("T") -> 1024L * 1024 * 1024
            unit.startsWith("M") -> 1024L * 1024
            unit.startsWith("K") -> 1024L
            else -> 1L
        }
        return (num * factor).toLong()
    }

    private fun formatOf(url: String, fallback: String): String = when {
        url.contains(".flac") -> "flac"
        url.contains(".ogg") -> "ogg"
        url.contains(".m4a") -> "m4a"
        else -> fallback
    }

    /**
     * flow 专用客户端：一条**内存 Cookie 罐**串起整串步骤。
     *
     * 5song 的取流要「先开详情页 → 再 POST 下载接口」，凭据在详情页的 `Set-Cookie` 里
     * （`secure_guest_token` 是 HttpOnly，页面正文里抠不到，`boot` 那种正则抓法拿它没辙）。
     * 只有会话罐能表达这种「上一步发给我的，下一步带回去」。
     *
     * `newBuilder()` 克隆 `Http.client`：并发闸、节奏闸、登录态注入、连接池全都保留，
     * Cookie 也不会跨域名串——罐子按域名匹配，5song 的 token 不会跑到夸克请求上。
     */
    private val flowClient by lazy {
        Http.client.newBuilder()
            .addInterceptor(com.yanchi.music.core.network.SessionCookies())
            .build()
    }

    /** 用指定 client 发一次（[fetch] 只走默认 client，flow 要带 Cookie 罐） */
    private suspend fun fetchWith(
        c: okhttp3.OkHttpClient,
        url: String,
        headers: Map<String, String>,
        body: RequestBody?,
    ): Resp = io {
        val call = Http.newCallWith(c, url, headers, body)
        val resp = try {
            call.execute()
        } catch (e: java.io.IOException) {
            throw Fails.network("网络不通：${e.message ?: e::class.java.simpleName}")
        }
        resp.use { Resp(it.code, it.body.bytes(), it.headers, it.request.url.toString()) }
    }

    /** 字段级解码，白名单只有 base64：先按标准字母表试，不中再按 URL-safe 试 */
    private fun decodeField(raw: String, decode: String): String? {
        val kind = decode.lowercase()
        if (kind != "base64") throw Fails.schema("$id 不认识的字段 decode：$decode")
        val t = raw.trim()
        if (t.isEmpty()) return null
        val padded = if (t.length % 4 == 0) t else t + "=".repeat(4 - t.length % 4)
        return runCatching {
            val bytes = runCatching { Base64.getDecoder().decode(padded) }
                .getOrElse { Base64.getUrlDecoder().decode(padded) }
            String(bytes, Charsets.UTF_8)
        }.getOrNull()
    }

    /**
     * 按直链后缀报音质（`qualityFromUrl`）。
     *
     * 夸克系一条链接背后可能是 FLAC 也可能是 MP3，详情页里写的格式到了这步已经拿不到；
     * 后缀是唯一还能拿到的事实。判不出来就退回声明值，不硬编一个更好听的说法。
     */
    private fun qualityOfUrl(url: String, fallback: Quality): Quality {
        val u = url.lowercase()
        return when {
            u.contains(".flac") || u.contains(".wav") || u.contains(".ape") || u.contains(".aiff") -> Quality.LOSSLESS
            u.contains(".mp3") || u.contains(".m4a") || u.contains(".aac") -> Quality.HIGH
            else -> fallback
        }
    }

    /**
     * 按 rank 过滤掉比偏好更高的档；配置顺序就是尝试顺序。
     *
     * [all] 打开时，先试不高于偏好的档，全失败再把剩下的按声明顺序补上——千千原来就是
     * 「选标准 → 1、2、3 依次试」，不开这个会让「选标准」在 rate=1 没授权时直接判死。
     */
    private fun orderedTiers(tiers: List<Tier>, preferred: Quality, all: Boolean): List<Tier> {
        val fit = tiers.filter { it.quality.rank <= preferred.rank }.ifEmpty { tiers.takeLast(1) }
        return if (all) fit + tiers.filter { it !in fit } else fit
    }

    // ---------------- 请求 ----------------

    /**
     * 主播卡 / 专辑详情这类「非搜索」的请求也吃 `retryOn` 退避。
     *
     * 起因：荔枝按接口分别风控（搜索放行、`vodapi/user` 可能 403），
     * 一次 403 就把主播页判成「没这个主播」，是把风控说成功能不存在。
     * 退避耗尽仍被拒就照实抛 `Fails.http`，不伪装成空。
     */
    private suspend fun fetchWithRetry(s: SearchConfig, ctx: Map<String, String>): String {
        if (s.retryOn.isEmpty()) {
            return call(
                s.url, s.method, s.params, s.headers, s.raw, ctx,
                sign = s.sign, body = s.body, contentType = s.contentType,
            )
        }
        var lastCode = 0
        repeat(s.retryTimes.coerceIn(1, 5)) { i ->
            val resp = callRaw(s.url, s.method, s.params, s.headers, s.raw, ctx, s.sign, s.body, s.contentType)
            if (resp.ok) {
                if (resp.body.isBlank()) throw Fails.schema("$id 返回了空 body")
                return resp.body
            }
            if (resp.code !in s.retryOn) throw Fails.http(id, resp.code, resp.body)
            lastCode = resp.code
            if (i < s.retryTimes - 1) {
                YLog.w(LOG, "$id 命中退避码 ${resp.code}，${s.retryDelayMs}ms 后重试（第 ${i + 1} 次）")
                delay(s.retryDelayMs)
            }
        }
        throw Fails.http(id, lastCode, "退避 ${s.retryTimes} 次仍被拒")
    }

    private suspend fun call(
        urlTpl: String,
        method: String,
        params: Map<String, String>,
        headers: Map<String, String>,
        raw: Boolean,
        ctx: Map<String, String>,
        probe: Boolean = false,
        sign: SignSpec? = null,
        body: Map<String, String> = emptyMap(),
        contentType: String? = null,
        bodyJson: String? = null,
        client: okhttp3.OkHttpClient? = null,
    ): String {
        val resp = callRaw(urlTpl, method, params, headers, raw, ctx, sign, body, contentType, bodyJson, client)
        if (!resp.ok) throw Fails.http(id, resp.code, resp.body)
        if (resp.body.isBlank()) throw Fails.schema("$id 返回了空 body")
        if (probe && resp.code !in 200..299) throw Fails.http(id, resp.code, resp.body)
        return resp.body
    }

    private suspend fun callRaw(
        urlTpl: String,
        method: String,
        params: Map<String, String>,
        headers: Map<String, String>,
        raw: Boolean,
        ctx: Map<String, String>,
        sign: SignSpec? = null,
        body: Map<String, String> = emptyMap(),
        contentType: String? = null,
        bodyJson: String? = null,
        /** flow 步骤传 [flowClient]，要的就是那条 Cookie 罐；其余调用留空走默认 */
        client: okhttp3.OkHttpClient? = null,
        /** 有值就整条请求改由 WebView 代发（见 [ViaSpec]），OkHttp 完全不参与 */
        via: ViaSpec? = null,
        /** 本次请求借用谁的身份（Cookie）；配置自己写了 Cookie 就不覆盖 */
        identityCookie: String? = null,
        /** 借来的浏览器 UA；只为让请求看起来和页面一致 */
        identityUa: String? = null,
    ): Resp {
        if (via != null) {
            // 先试原生直连：带这份身份（CookieManager + CookieStore 合并）走 OkHttp，
            // 过了就不开页面。失败再退到抓页面 —— 开页是兜底，不是首选。
            if (via.native) {
                val host = runCatching { fill(urlTpl, ctx).toHttpUrlOrNull()?.host }.getOrNull()
                val who = host?.let {
                    runCatching {
                        WebIdentity.of(it, if (via.mobileUa) HiddenShell.UA_ANDROID else HiddenShell.UA_DESKTOP)
                    }.getOrNull()
                }
                if (who == null) {
                    YLog.i(LOG, "$id via：$host 没有登录态，直接开页")
                } else {
                    val hit = runCatching {
                        callRaw(
                            urlTpl = urlTpl, method = method, params = params,
                            headers = headers, raw = raw, ctx = ctx, sign = sign, body = body,
                            contentType = contentType, bodyJson = bodyJson, client = client,
                            via = null, identityCookie = who.cookie, identityUa = who.ua,
                        )
                    }.getOrNull()
                    if (hit != null && hit.bytes.isNotEmpty()) {
                        YLog.i(LOG, "$id via=native 先过（没开页，${hit.bytes.size}B）")
                        return hit
                    }
                    YLog.i(LOG, "$id via=native 没过，退到开页面")
                }
            }
            val page = fill(via.page, ctx)
            val body = HiddenWeb.grab(
                pageUrl = page,
                match = via.match,
                waitMs = via.waitMs,
                cookieHost = via.cookieHost,
                mobileUa = via.mobileUa,
                clickJs = via.click,
            ) ?: throw Fails.network(
                "$id 走 web 没取到数据：在 ${page} 里没截到含「${via.match}」的请求。" +
                    "常见三种原因——WebView 没就绪、页面没发这条请求（UA 选错或要登录）、" +
                    "或者这台机器的出口 IP 已被站点风控（那就不是配置的事）",
            )
            YLog.i(LOG, "$id via=web 拿到 ${body.length}B（${via.match}）")
            return Resp(200, body.toByteArray(Charsets.UTF_8), okhttp3.Headers.headersOf(), page)
        }
        val base = fill(urlTpl, ctx)
        val builder = base.toHttpUrlOrNull()
            ?: throw Fails.schema("$id 的 URL 拼不出来：$base")

        val filled = LinkedHashMap<String, String>()
        params.forEach { (k, v) -> filled[k] = fill(v, ctx) }
        // 签名：先把 add 里要补的参数（timestamp 之类）填进来，再算，最后把结果当成普通参数加回去。
        // 顺序要紧——签名本身不能参与摘要，否则永远算不出服务器认的值。
        //
        // `kind` 是白名单算法（目前只有 wbi）：它产出的是**整条 query**，编码规则也和 OkHttp 不同
        // （值先去 `!'()*` 再 URL 编码），所以必须整条替换 query，不能再让 addQueryParameter 重编一次
        // —— 一重编，md5 用的串和真正发出去的串就不是同一个了。
        var wholeQuery: String? = null
        if (sign != null) {
            sign.add.forEach { (k, v) -> filled[k] = fill(v, ctx) }
            if (sign.kind == "wbi") {
                val hs0 = headers.mapValues { (_, v) -> fill(v, ctx) }
                val key = WbiSign.key(hs0)
                if (key.isNullOrBlank()) YLog.w(LOG, "wbi 没取到 mixinKey，这条请求会退化成裸 query")
                wholeQuery = WbiSign.signQuery(filled, key)
            } else {
                filled[sign.param] = Signs.digest(sign, filled, builder.encodedPath)
            }
        }

        val url = if (wholeQuery != null) {
            val glue = if (base.contains('?')) "&" else "?"
            base + glue + wholeQuery
        } else {
            builder.newBuilder().apply {
                filled.forEach { (k, v) -> addQueryParameter(k, v) }
            }.build().toString()
        }

        val hs = LinkedHashMap(headers.mapValues { (_, v) -> fill(v, ctx) })
        // 借来的身份：配置和引导都没写 Cookie 时才用
        identityCookie?.let {
            if (it.isNotBlank() && hs.keys.none { k -> k.equals("Cookie", ignoreCase = true) }) hs["Cookie"] = it
        }
        identityUa?.let {
            if (it.isNotBlank() && hs.keys.none { k -> k.equals("User-Agent", ignoreCase = true) }) hs["User-Agent"] = it
        }
        // 引导取到的 Cookie 拼到每个请求上；配置自己写了 Cookie 就以配置为准（那是登录态，不能被覆盖）
        bootCookie?.let { if (hs.keys.none { k -> k.equals("Cookie", ignoreCase = true) }) hs["Cookie"] = it }
        // 引导到的登录态也可以放请求头（有些站只认头，不认 Cookie）；配置自己写了同名头就不覆盖
        bootHeaders.forEach { (name, value) ->
            if (hs.keys.none { k -> k.equals(name, ignoreCase = true) }) hs[name] = value
        }
        val reqBody = requestBodyOf(body, contentType, ctx, bodyJson)
        val resp = if (client == null) fetch(url, hs, raw, reqBody) else fetchWith(client, url, hs, reqBody)
        return decodeResp(resp)
    }

    /**
     * 响应体解密，`SourceConfig.decode` 只认白名单。
     *
     * 明文响应照样从这儿过——`MiguCrypto.decode` 自带自检（`AB CD 01` 头或 `signature: 1`），
     * 没加密就原样返回，所以源里写一次 `decode` 不用管哪个接口加过密。
     */
    private fun decodeResp(resp: Resp): Resp {
        return when (cfg.decode?.lowercase()) {
            null, "none" -> resp
            "migu" -> {
                val fixed = MiguCrypto.decode(resp.bytes, resp.header("signature"))
                if (fixed === resp.bytes) resp
                else {
                    YLog.i(LOG, "$id 解密 ${resp.bytes.size}B -> ${String(fixed, Charsets.UTF_8).take(48)}")
                    Resp(resp.code, fixed, resp.headers, resp.url)
                }
            }
            else -> throw Fails.schema("$id 不认识的 decode：${cfg.decode}")
        }
    }

    /**
     * 把配置里的 `body` 变成请求体。
     *
     * 表单用 `FormBody`——它会自己做 URL 编码；手写 `k=v&k=v` 拼中文和 `&` 一定出事
     * （煎饼搜、音乐库的手写版都是手拼 + URLEncoder，这里照同一套语义）。
     * `contentType` 含 `json` 时按 JSON 对象发：值保持字符串，不猜类型。
     * body 为空就是 null，`method` 写了 POST 也只是发个空 POST。
     */
    private fun requestBodyOf(
        body: Map<String, String>,
        contentType: String?,
        ctx: Map<String, String>,
        bodyJson: String? = null,
    ): RequestBody? {
        // 整段 JSON：模板填完直接发。夸克要 `"fids":["…"]` 这种嵌套，`body` 的「名=值」拼不出来
        if (bodyJson != null) {
            val text = fill(bodyJson, ctx)
            runCatching { AppJson.parseToJsonElement(text) }
                .onFailure { throw Fails.schema("$id 的 bodyJson 填完不是合法 JSON：${text.take(80)}") }
            return text.toRequestBody((contentType ?: "application/json").toMediaType())
        }
        if (body.isEmpty()) return null
        val filled = body.mapValues { (_, v) -> fill(v, ctx) }
        return if (contentType?.contains("json", ignoreCase = true) == true) {
            val o = buildJsonObject { filled.forEach { (k, v) -> put(k, v) } }
            o.toString().toRequestBody(contentType.toMediaType())
        } else {
            FormBody.Builder().apply { filled.forEach { (k, v) -> add(k, v) } }.build()
        }
    }

    // ---------------- 变量 ----------------

    private fun vars(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        // 内建时间变量：一次请求内只取一次钟，免得 timestamp 和签名跨秒（那是最难查的一类 403）
        val ms = System.currentTimeMillis()
        out["ms"] = ms.toString()
        out["now"] = (ms / 1000).toString()
        out["nowSec"] = (ms / 1000).toString()
        out.putAll(stable)
        bootVars?.let { out.putAll(it) }
        cfg.vars.forEach { (k, v) ->
            if (v.startsWith("rand:")) out[k] = generate(v)
        }
        // 本地登录态：每次取值现读 CookieStore，登录/登出立刻生效（QQ 音乐的 uin 就是这条）
        cfg.cookieVars.forEach { (k, rule) -> out[k] = cookieVarOf(rule) }
        return out
    }

    private fun cookieVarOf(rule: CookieVar): String {
        val raw = runCatching { com.yanchi.music.core.auth.CookieStore.cookieFor(rule.domain) }.getOrNull().orEmpty()
        val picked = if (rule.pattern.isNullOrBlank()) raw else runCatching {
            Regex(rule.pattern).find(raw)?.groupValues?.getOrNull(rule.group)
        }.getOrNull().orEmpty()
        val trimmed = picked.trim().let { s ->
            rule.trimStart?.let { s.trimStart(*it.toCharArray()) } ?: s
        }
        return trimmed.ifBlank { rule.default }
    }

    private fun generate(spec: String): String = when {
        spec == "md5uuid" -> md5(UUID.randomUUID().toString())
        spec == "uuid" -> UUID.randomUUID().toString()
        spec.startsWith("rand:") -> {
            val body = spec.removePrefix("rand:")
            val a = body.substringBefore('-').trim().toIntOrNull() ?: 0
            val b = body.substringAfter('-', "").trim().toIntOrNull() ?: 999_999
            if (b <= a) a.toString() else Random.nextInt(a, b).toString()
        }
        else -> spec
    }

    /**
     * 把 `extra` 里的 JSON 摊平成 `${extra.hq}` 这种变量。
     *
     * 只摊一层：`{"sq":"…","hq":"…"}` 够用，套娃的载荷说明这个源该留 Kotlin。
     * 解析不了就当没有——extra 也可能是旧源的单串。
     */
    /**
     * 曲目上下文：取流、歌词、详情共用一份。
     *
     * 曾各自拼一份，结果 `lyric()` 那份漏了 `songIdBare`，qq 歌词写了 `${songIdBare}` 就
     * 整条链「引用了没定义的变量」静默变 null——10 首歌全没歌词，界面上只显示「暂无歌词」。
     * 以后加变量只改这里。
     */
    private fun songVars(song: Song): Map<String, String> = extraVars(song.extra) + mapOf(
        "songId" to song.id,
        // 大部分源的 id 带 `源名:` 前缀，取流/歌词要的是裸 id
        "songIdBare" to song.id.substringAfter(':'),
        "title" to song.title,
        "artist" to song.artist,
        "durationMs" to song.durationMs.toString(),
        "extra" to song.extra,
    )

    private fun extraVars(extra: String): Map<String, String> {
        if (!extra.trimStart().startsWith("{")) return emptyMap()
        val obj = runCatching { AppJson.parseToJsonElement(extra).jsonObject }.getOrNull() ?: return emptyMap()
        return obj.entries.mapNotNull { (k, v) ->
            (v as? JsonPrimitive)?.contentOrNull?.let { "extra.$k" to it }
        }.toMap()
    }

    private fun fill(tpl: String, ctx: Map<String, String>): String =
        TPL.replace(tpl) { m ->
            val v = ctx[m.groupValues[1]]
                ?: throw Fails.schema("$id 的配置引用了没定义的变量 \${${m.groupValues[1]}}")
            when (val mode = m.groupValues[2]) {
                "", "raw" -> v
                // 塞进 URL 路径段的关键词：`另类/独立` 里的斜杠不编码会多切一层，站点直接 404
                "path" -> URLEncoder.encode(v, "UTF-8").replace("+", "%20")
                // 自己拼 query 时用（params 走 addQueryParameter，不需要）
                "q", "query" -> URLEncoder.encode(v, "UTF-8")
                else -> throw Fails.schema("$id 的变量修饰符 :$mode 不认识（只认 path / q）")
            }
        }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** 模板填充的宽容版：变量没定义就原样留着，别让一个可选字段把整次搜索炸掉 */
    private fun fillSoft(tpl: String, ctx: Map<String, String>): String =
        if (!tpl.contains("\${")) tpl
        else runCatching { fill(tpl, ctx) }.getOrElse { tpl }

    /** 一行候选数据。三种站点形态收敛到这一层，上面的取值逻辑就不用各写一遍。 */
    private sealed interface Row {
        class Json(val el: JsonElement) : Row
        class Regex(val m: MatchResult) : Row
        class Dom(val el: Element) : Row
    }

    /**
     * 日志模块名带上源 id：以前所有声明式源共用 `decl`，真机日志里
     * 「哪一段是哪个源」只能靠正文里的 id 猜；单测里还会被辅助函数套错 tag。
     */
    private val LOG: String get() = "decl/$id"

    private companion object {

        /** 只认 `${name}` / `${extra.hq}`；不认裸 `$name`，免得和 URL 里真实的 $ 打架 */
        val TPL = Regex("""\$\{([\w.]+)(?::(\w+))?\}""")

        val TAG = Regex("<[^>]+>")
        val BR = Regex("(?i)<br\\s*/?>")
        const val AMP = "&amp;"
        const val QUOT = "&quot;"
        const val APOS = "&#39;"
        const val NBSP = "&nbsp;"
    }
}
