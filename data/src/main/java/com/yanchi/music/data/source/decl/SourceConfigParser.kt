package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.SourceSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
/**
 * 把 JSON 文本读成 [SourceConfig]。只认 `schema=1`，其余直接报错，不猜。
 *
 * 注意每个 `parseXxx` 都**不做兜底**：缺字段就报出是哪个源的哪个段缺什么，而不是悄悄给个
 * 默认值——默认值会让「源坏了」变成一个跑到真机上才发现的问题。
 */
object SourceConfigParser {

    const val SCHEMA = 1

    /**
     * `sign.kind` 的白名单。
     * - `wbi`：B 站，整条 query（`wts` + `w_rid`）由 `core/crypto/WbiSign` 自产，配置只写一行点名。
     *
     * 加值必须同步补 `DeclarativeSource.callRaw` 的执行分支，否则配置写了名字却不签。
     */
    private val SIG_KINDS = listOf("wbi")

    fun parse(text: String): SourceConfig {
        val o = AppJson.parseToJsonElement(text).jsonObject
        val schema = o.str("schema")?.toIntOrNull() ?: SCHEMA
        require(schema == SCHEMA) { "schema=$schema 不认识，当前只认 $SCHEMA" }

        val id = o.str("id")?.trim().orEmpty()
        require(id.isNotEmpty()) { "缺 id" }
        require(id.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "id 只允许字母数字下划线：$id" }
        val name = o.str("displayName")?.trim().takeUnless { it.isNullOrEmpty() } ?: id

        val search = o.obj("search") ?: error("缺 search 段")
        // 判模式要看对象在不在，不能看 str()——regex / dom 是对象，str() 恒为 null
        val mode = when {
            search.obj("regex") != null -> "regex"
            search.obj("dom") != null -> "dom"
            search.str("listPath") != null -> "json"
            search.strList("listPaths").isNotEmpty() -> "json"
            else -> error("search 必须给 listPath / regex / dom 之一")
        }

        val cfg = SourceConfig(
            schema = schema,
            id = id,
            displayName = name,
            group = o.str("group") ?: SourceSpec.GROUP_AGGREGATE,
            note = o.str("note").orEmpty(),
            login = o.str("login")?.toBooleanStrictOrNull() ?: false,
            requiresLogin = o.str("requiresLogin")?.takeIf { it.isNotBlank() },
            kinds = o.strList("kinds")
                .mapNotNull { runCatching { MediaKind.valueOf(it.uppercase()) }.getOrNull() }
                .toSet()
                .ifEmpty { setOf(MediaKind.AUDIO) },
            qualities = o.strList("qualities")
                .mapNotNull { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                .ifEmpty { Quality.fallbackChain },
            vars = o.map("vars"),
            search = parseSearch(search, mode),
            stream = o.obj("stream")?.let { parseStream(it) },
            lyric = o.obj("lyric")?.let { parseLyric(it) },
            boot = o.obj("boot")?.let { parseBoot(it) },
            albums = o.obj("albums")?.entries?.mapNotNull { (k, v) ->
                val a = v as? JsonObject ?: return@mapNotNull null
                val card = a.obj("card")?.let { parseSearch(it, "json") } ?: return@mapNotNull null
                k.uppercase() to AlbumSpec(
                    kind = a.str("kind") ?: "album",
                    card = card,
                    detail = a.obj("detail")?.let { d ->
                        AlbumDetailSpec(
                            songs = parseSearch(d, "json"),
                            meta = d.map("meta"),
                            info = d.obj("info")?.let { parseSearch(it, "json", needSongFields = false) },
                            pages = d.str("pages")?.toIntOrNull()?.coerceIn(1, 20) ?: 1,
                        )
                    },
                )
            }?.toMap().orEmpty(),
            artist = o.obj("artist")?.let { parseArtist(it) },
            decode = o.str("decode")?.trim()?.takeIf { it.isNotEmpty() },
            encode = o.str("encode")?.trim()?.takeIf { it.isNotEmpty() },
            cookieVars = o.obj("cookieVars")?.entries?.mapNotNull { (k, v) ->
                val rule = when (v) {
                    is JsonPrimitive -> CookieVar(domain = v.contentOrNull.orEmpty())
                    is JsonObject -> CookieVar(
                        domain = v.str("domain").orEmpty(),
                        pattern = v.str("pattern")?.takeIf { it.isNotBlank() },
                        group = v.str("group")?.toIntOrNull() ?: 1,
                        trimStart = v.str("trimStart")?.takeIf { it.isNotEmpty() },
                        default = v.str("default").orEmpty(),
                    )
                    else -> null
                } ?: return@mapNotNull null
                if (rule.domain.isBlank()) error("cookieVars.$k 缺 domain") else k to rule
            }?.toMap().orEmpty(),
            enrich = o.obj("enrich")?.let { e ->
                EnrichSpec(
                    url = e.str("url")?.takeIf { it.isNotBlank() } ?: error("enrich 缺 url"),
                    headers = e.map("headers"),
                    params = e.map("params"),
                    durationPath = e.str("durationPath")?.takeIf { it.isNotBlank() }
                        ?: error("enrich 缺 durationPath"),
                    unit = e.str("unit") ?: "s",
                )
            },
            charts = (o["charts"] as? JsonArray)?.mapNotNull { el ->
                val c = el as? JsonObject ?: return@mapNotNull null
                val cid = c.str("id")?.trim().takeIf { !it.isNullOrEmpty() } ?: return@mapNotNull null
                val cmode = when {
                    c.obj("regex") != null -> "regex"
                    c.obj("dom") != null -> "dom"
                    else -> "json"
                }
                ChartSpec(id = cid, name = c.str("name") ?: cid, search = parseSearch(c, cmode))
            }.orEmpty(),
            feeds = o.obj("feeds")?.entries?.mapNotNull { (k, v) ->
                val f = v as? JsonObject ?: return@mapNotNull null
                val words = f.strOrList("words")
                if (words.isEmpty()) return@mapNotNull null
                k.uppercase() to FeedSpec(words = words, perPage = f.str("perPage")?.toIntOrNull() ?: 2)
            }?.toMap().orEmpty(),
        )

        // 签名写在配置里，算错不会当场报错——所以装载前先按自检向量验一遍，对不上就不装这条源。
        listOfNotNull(cfg.search.sign, cfg.stream?.sign).forEach { spec ->
            Signs.problem(spec)?.let { error("$id 的 sign $it") }
        }
        return cfg
    }

    /**
     * 单段取数的解析入口，给**直播配置**（[LiveConfig]）用。
     *
     * 直播的推荐流 / 搜索 / 分区页和音乐源的 `search` 是同一种东西——一条请求 + 一份字段规则，
     * 所以这里不再造一套 DSL，直接借 `search` 的解析；只是不要求产出 `Song`（不强制 id/title）。
     */
    internal fun queryOf(o: JsonObject): SearchConfig {
        val mode = when {
            o.obj("regex") != null -> "regex"
            o.obj("dom") != null -> "dom"
            o.str("listPath") != null -> "json"
            o.strList("listPaths").isNotEmpty() -> "json"
            else -> "json"
        }
        return parseSearch(o, mode, needSongFields = false)
    }

    private fun parseSearch(o: JsonObject, mode: String, needSongFields: Boolean = true): SearchConfig {
        // `albumDetail.info` 这类只取容器信息的请求没有 fields（它不产 Song），放行
        val fieldsObj = o.obj("fields")
        if (needSongFields) require(fieldsObj != null) { "search.fields 缺失" }
        val fields = fieldsObj?.let { parseFields(it) }.orEmpty()
        if (needSongFields) {
            require(fields.containsKey("id")) { "search.fields 缺 id" }
            require(fields.containsKey("title")) { "search.fields 缺 title" }
        }

        val regex = o.obj("regex")
        val dom = o.obj("dom")

        return SearchConfig(
            url = o.str("url")?.takeIf { it.isNotBlank() } ?: error("search.url 缺失"),
            method = (o.str("method") ?: "GET").uppercase(),
            params = o.map("params"),
            headers = o.map("headers"),
            raw = o.str("raw")?.toBooleanStrictOrNull() ?: false,
            cookie = o.str("cookie")?.toBooleanStrictOrNull() ?: true,
            limit = o.str("limit"),
            fields = fields,
            coverBase = o.str("coverBase"),
            listPath = if (mode == "json") o.str("listPath") else null,
            listPaths = if (mode == "json") o.strList("listPaths") else emptyList(),
            regexItems = regex?.str("items"),
            regexDotall = regex?.str("dotall")?.toBooleanStrictOrNull() ?: true,
            regexMultiLine = regex?.str("multiline")?.toBooleanStrictOrNull() ?: true,
            domItems = dom?.str("items"),
            sign = o.obj("sign")?.let { parseSign(it) },
            via = o.obj("via")?.let { parseVia(it) },
            retryFirstWord = o.str("retryFirstWord")?.toBooleanStrictOrNull() ?: false,
            extraFields = o.obj("extraFields")?.let { parseFields(it) }.orEmpty(),
            body = o.map("body"),
            contentType = o.str("contentType")?.takeIf { it.isNotBlank() },
            emptyOn = o.strOrList("emptyOn").mapNotNull { it.toIntOrNull() },
            retryOn = o.strOrList("retryOn").mapNotNull { it.toIntOrNull() },
            retryTimes = o.str("retryTimes")?.toIntOrNull() ?: 3,
            retryDelayMs = o.str("retryDelayMs")?.toLongOrNull() ?: 1500L,
            fallbacks = o.arr("fallbacks")?.mapNotNull { el ->
                val f = el as? JsonObject ?: return@mapNotNull null
                FallbackSpec(
                    params = f.map("params"),
                    body = f.map("body"),
                    min = f.str("min")?.toIntOrNull(),
                )
            }.orEmpty(),
            filter = o.obj("filter")?.let { f ->
                val p = f.str("path")?.takeIf { it.isNotBlank() } ?: return@let null
                FilterSpec(
                    path = p,
                    startsWith = f.str("startsWith")?.takeIf { it.isNotBlank() },
                    contains = f.str("contains")?.takeIf { it.isNotBlank() },
                    notContains = f.str("notContains")?.takeIf { it.isNotBlank() },
                    equals = f.str("equals")?.takeIf { it.isNotBlank() },
                )
            },
        )
    }

    private fun parseStream(o: JsonObject) = StreamConfig(
        url = o.str("url")?.takeIf { it.isNotBlank() },
        method = (o.str("method") ?: "GET").uppercase(),
        params = o.map("params"),
        headers = o.map("headers"),
        raw = o.str("raw")?.toBooleanStrictOrNull() ?: false,
        cookie = o.str("cookie")?.toBooleanStrictOrNull() ?: true,
        urlPath = o.str("urlPath"),
        urlPaths = o.strList("urlPaths").filter { it.isNotBlank() },
        match = o.strOrList("match"),
        join = o.str("join").orEmpty(),
        direct = o.str("direct"),
        tiers = o.arr("tiers")?.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val q = t.str("quality")
                ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                ?: Quality.EXHIGH
            Tier(
                params = t.map("params"),
                quality = q,
                format = t.str("format") ?: "mp3",
                urlPath = t.str("urlPath")?.takeIf { it.isNotBlank() },
                sizeFrom = t.str("sizeFrom")?.takeIf { it.isNotBlank() },
                formatFrom = t.str("formatFrom")?.takeIf { it.isNotBlank() },
            )
        }.orEmpty(),
        quality = o.str("quality")
            ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
            ?: Quality.EXHIGH,
        format = o.str("format") ?: "mp3",
        formatFromUrl = o.str("formatFromUrl")?.toBooleanStrictOrNull() ?: false,
        qualityFromUrl = o.str("qualityFromUrl")?.toBooleanStrictOrNull() ?: false,
        probe = o.str("probe")?.toBooleanStrictOrNull() ?: false,
        replace = o.pairs("replace"),
        playHeaders = o.map("playHeaders").ifEmpty { o.map("headers") },
        playHeadersOff = o.obj("playHeadersOff")?.entries?.mapNotNull { (host, v) ->
            val keys = (v as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            if (keys.isEmpty()) null else host to keys
        }?.toMap().orEmpty(),
        tryAllTiers = o.str("tryAllTiers")?.toBooleanStrictOrNull() ?: false,
        sign = o.obj("sign")?.let { parseSign(it) },
        formatFrom = o.str("formatFrom")?.takeIf { it.isNotBlank() },
        sizeFrom = o.str("sizeFrom")?.takeIf { it.isNotBlank() },
        qualityBy = o.arr("qualityBy")?.mapNotNull { el ->
            val q = el as? JsonObject ?: return@mapNotNull null
            val quality = q.str("quality")
                ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                ?: return@mapNotNull null
            val path = q.str("path") ?: return@mapNotNull null
            QualityRule(
                path = path,
                min = q.str("min")?.toLongOrNull(),
                equals = q.str("equals"),
                contains = q.str("contains")?.takeIf { it.isNotBlank() },
                quality = quality,
            )
        }.orEmpty(),
        body = o.map("body"),
        contentType = o.str("contentType")?.takeIf { it.isNotBlank() },
        prepare = o.obj("prepare")?.let { parseStep(it) },
        flow = o.arr("flow")?.mapNotNull { el ->
            val f = el as? JsonObject ?: return@mapNotNull null
            FlowStep(
                name = f.str("name")?.takeIf { it.isNotBlank() } ?: error("flow 每一步都要 name"),
                step = parseStep(f),
                poll = f.obj("poll")?.let { p ->
                    PollSpec(
                        path = p.str("path") ?: error("flow.poll 缺 path"),
                        until = p.str("until") ?: error("flow.poll 缺 until"),
                        times = p.str("times")?.toIntOrNull() ?: 5,
                        delayMs = p.str("delayMs")?.toLongOrNull() ?: 800L,
                    )
                },
            )
        }.orEmpty(),
        follow = o.str("follow")?.toBooleanStrictOrNull() ?: false,
        followNotHost = o.str("followNotHost")?.takeIf { it.isNotBlank() },
        live = o.obj("live")?.let { l ->
            LiveStream(
                prefix = l.str("prefix")?.takeIf { it.isNotBlank() } ?: "live:",
                url = l.str("url")?.takeIf { it.isNotBlank() } ?: error("stream.live 缺 url"),
                quality = l.str("quality")
                    ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                    ?: Quality.STANDARD,
                format = l.str("format") ?: "mp3",
                headers = l.map("headers"),
            )
        },
    )

    /**
     * `artist` 段：主体 + 热门歌曲（+ 专辑墙）。三段都按 `json` 解析。
     * `info` / `albums` 不产 Song，所以放开「必须有 id/title」那两条硬要求。
     */
    private fun parseArtist(o: JsonObject): ArtistSpec {
        val info = o.obj("info") ?: error("artist 缺 info 段")
        val songs = o.obj("songs") ?: error("artist 缺 songs 段")
        return ArtistSpec(
            info = parseSearch(info, "json", needSongFields = false),
            infoPath = info.str("path")?.takeIf { it.isNotBlank() },
            songs = parseSearch(songs, "json"),
            albums = o.obj("albums")?.let { parseSearch(it, "json", needSongFields = false) },
        )
    }

    /** `lyric` 段：两步，字段名写死，不搞「任意步数」 */
    private fun parseLyric(o: JsonObject): LyricConfig {
        // search 段可省（单请求歌词），download 段必须有
        val up = o.obj("search")
        val dl = o.obj("download") ?: error("lyric 缺 download 段")
        return LyricConfig(
            searchUrl = up?.str("url")?.takeIf { it.isNotBlank() },
            searchParams = up?.map("params").orEmpty(),
            searchHeaders = up?.map("headers").orEmpty(),
            listPath = up?.str("listPath")?.takeIf { it.isNotBlank() },
            idPath = up?.str("idPath") ?: "id",
            keyPath = up?.str("keyPath") ?: "accesskey",
            downloadUrl = dl.str("url")?.takeIf { it.isNotBlank() } ?: error("lyric.download.url 缺失"),
            downloadParams = dl.map("params"),
            downloadHeaders = dl.map("headers"),
            contentPath = dl.str("contentPath") ?: "content",
            base64 = dl.str("base64")?.toBooleanStrictOrNull() ?: false,
            mustContain = dl.str("mustContain") ?: "[0",
            downloadBody = dl.map("body"),
            downloadContentType = dl.str("contentType")?.takeIf { it.isNotBlank() },
            downloadSelector = dl.str("selector")?.takeIf { it.isNotBlank() },
        )
    }

    /** `boot` 段：一次请求 + 取哪些值 + 哪个值当 Cookie */
    private fun parseBoot(o: JsonObject): BootSpec {
        val step = parseStep(o.obj("step") ?: o)
        return BootSpec(
            step = step,
            cookie = o.str("cookie")?.takeIf { it.isNotBlank() },
            header = o.map("header"),
        )
    }

    /**
     * 一次前置请求。`boot` 允许把请求字段写在自己身上（省一层 `step`），
     * `stream.prepare` 直接就是这一坨。
     */
    private fun parseStep(o: JsonObject): StepSpec = StepSpec(
        url = o.str("url")?.takeIf { it.isNotBlank() } ?: error("step 缺 url"),
        method = (o.str("method") ?: "GET").uppercase(),
        params = o.map("params"),
        headers = o.map("headers"),
        body = o.map("body"),
        bodyJson = o.str("bodyJson")?.takeIf { it.isNotBlank() },
        contentType = o.str("contentType")?.takeIf { it.isNotBlank() },
        raw = o.str("raw")?.toBooleanStrictOrNull() ?: false,
        sign = o.obj("sign")?.let { parseSign(it) },
        take = o.obj("take")?.let { parseFields(it) }.orEmpty(),
        alt = o.strList("alt"),
        altBodies = o.strList("altBodies"),
    )

    /**
     * `via`：借 WebView 的页面身份取数。
     *
     * `web` 和 `page` 两个键都收，但必须写一个——只写 match 不写页面等于没地方去借身份，
     * 装载时报错比运行时空转好。`wait` 会被夹到 2~120 秒。
     */
    private fun parseVia(o: JsonObject): ViaSpec {
        val page = (o.str("web") ?: o.str("page"))?.trim().orEmpty()
        if (page.isEmpty()) error("via 缺 web（要先打开哪个页面）")
        val match = o.str("match")?.trim().orEmpty()
        if (match.isEmpty()) error("via 缺 match（页面发出的哪条请求）")
        return ViaSpec(
            page = page,
            match = match,
            waitMs = o.str("wait")?.toLongOrNull()?.coerceIn(2_000, 120_000) ?: 20_000L,
            cookieHost = o.str("cookieHost")?.takeIf { it.isNotBlank() },
            mobileUa = o.str("mobileUa")?.toBooleanStrictOrNull() ?: true,
            click = o.str("click")?.takeIf { it.isNotBlank() },
            native = o.str("native")?.toBooleanStrictOrNull() ?: true,
        )
    }

    /** `sign` 段：拼串规则 + 摘要算法 + 自检向量，没有第四样东西 */
    private fun parseSign(o: JsonObject): SignSpec {
        val st = o.obj("selfTest")?.let { t ->
            SignTest(
                params = t.map("params"),
                expect = t.str("expect") ?: error("sign.selfTest 缺 expect"),
                path = t.str("path") ?: "/",
            )
        }
        val kind = o.str("kind")?.takeIf { it.isNotBlank() }?.lowercase()
        // 白名单：加算法就得到这里登记，而且要一起补齐执行分支 —— 别让配置写个陌生名字后静默不签
        if (kind != null && kind !in SIG_KINDS) {
            error("sign.kind 只认 $SIG_KINDS，写的是「$kind」")
        }
        return SignSpec(
            kind = kind,
            param = o.str("param") ?: "sign",
            algo = (o.str("algo") ?: "md5").lowercase(),
            input = o.str("input") ?: "\${paramsSorted}",
            salt = o.str("salt").orEmpty(),
            saltFirst = o.str("saltFirst")?.toBooleanStrictOrNull() ?: false,
            strip = o.str("strip"),
            charSort = o.str("charSort")?.toBooleanStrictOrNull() ?: false,
            upper = o.str("upper")?.toBooleanStrictOrNull() ?: false,
            add = o.map("add"),
            selfTest = st,
        )
    }

    /** 字段既可写成字符串（= 路径），也可写成对象 */
    private fun parseFields(o: JsonObject): Map<String, FieldRule> =
        o.entries.mapNotNull { (key, v) ->
            when (v) {
                is JsonPrimitive -> v.contentOrNull?.let { key to FieldRule(path = it) }
                is JsonObject -> key to FieldRule(
                    path = v.str("path"),
                    group = v.str("group")?.toIntOrNull(),
                    selector = v.str("selector"),
                    attr = v.str("attr"),
                    // `regex` 是 `pattern` 的别名：写 step 的 take 时，脑子里想的是「正则」而不是「模式」
                    pattern = v.str("pattern") ?: v.str("regex"),
                    join = v.str("join").orEmpty(),
                    prefix = v.str("prefix").orEmpty(),
                    suffix = v.str("suffix").orEmpty(),
                    trim = v.str("trim")?.toBooleanStrictOrNull() ?: true,
                    stripTags = v.str("stripTags")?.toBooleanStrictOrNull() ?: false,
                    before = v.str("before"),
                    replace = v.pairs("replace"),
                    // id / title 恒为必需，避免某个源漏写导致整条脏数据进列表
                    required = v.str("required")?.toBooleanStrictOrNull() ?: (key == "id" || key == "title"),
                    unit = v.str("unit"),
                    fixed = v.str("fixed"),
                    default = v.str("default"),
                    thenPath = v.str("thenPath")?.takeIf { it.isNotBlank() },
                    decode = v.str("decode")?.takeIf { it.isNotBlank() },
                    thenPattern = v.str("thenPattern")?.takeIf { it.isNotBlank() },
                )
                else -> null
            }
        }.toMap()

    /** 既能写一个字符串，也能写字符串数组 */
    private fun JsonObject.strOrList(k: String): List<String> =
        when (val v = this[k]) {
            is JsonPrimitive -> listOfNotNull(v.contentOrNull?.takeIf { it.isNotBlank() })
            is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() } }
            else -> emptyList()
        }

    private fun JsonObject.pairs(k: String): List<Pair<String, String>> =
        arr(k)?.mapNotNull { el ->
            val a = el as? JsonArray ?: return@mapNotNull null
            val from = (a.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val to = (a.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            from to to
        } ?: emptyList()
}
