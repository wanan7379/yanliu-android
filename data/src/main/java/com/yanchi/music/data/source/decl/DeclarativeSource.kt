package com.yanchi.music.data.source.decl

import com.yanchi.music.core.crypto.MiguCrypto
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.source.Fails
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
    override val kinds = cfg.kinds

    override fun supportedQualities(): List<Quality> = cfg.qualities

    /**
     * 歌词：配置里给了 `lyric` 段就走两步（找候选 → 下 LRC），没给就是没有歌词。
     *
     * 全程吞异常返回 null：歌词拿不到不该让播放页报错，和手写源的 `runCatching` 一致。
     */
    override suspend fun lyric(song: Song): String? = io {
        val l = cfg.lyric ?: return@io null
        ensureBoot()
        runCatching {
            val base = vars() + extraVars(song.extra) + mapOf(
                "songId" to song.id,
                "title" to song.title,
                "artist" to song.artist,
                "durationMs" to song.durationMs.toString(),
                // 少这个，`${extra}` 一填就抛「引用了没定义的变量」，歌词整条链静默变 null
                "extra" to song.extra,
            )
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
            text.takeIf { it.contains(l.mustContain) }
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

            val rows: List<Row> = when {
                s.listPath != null -> {
                    val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(body) }
                    val arr = JsonPath.pick(root, s.listPath) as? JsonArray ?: emptyList()
                    arr.map { Row.Json(it) }
                }
                s.regexItems != null -> regexRows(body, s)
                s.domItems != null -> Jsoup.parse(body).select(s.domItems).map { Row.Dom(it) }
                else -> emptyList()
            }

            val songs = rows.mapNotNull { mapSong(it, s) }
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

    private fun regexRows(body: String, s: SearchConfig): List<Row> {
        val opts = buildSet {
            if (s.regexDotall) add(RegexOption.DOT_MATCHES_ALL)
            if (s.regexMultiLine) add(RegexOption.MULTILINE)
        }
        val re = runCatching { Regex(s.regexItems!!, opts) }
            .getOrElse { throw Fails.schema("$id 的 regex.items 写错了：${it.message}") }
        return re.findAll(body).map { Row.Regex(it) }.toList()
    }

    private fun mapSong(row: Row, s: SearchConfig): Song? {
        val f = s.fields

        fun value(key: String): String? {
            val rule = f[key] ?: return null
            rule.fixed?.let { return it }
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
            val obj = s.extraFields.mapValues { (_, p) -> jsonText(row, p).orEmpty() }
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

    /** [clean] 的后半段：标签、实体、截断、替换、trim、前缀。step 的取值也走这一套 */
    private fun polish(raw: String, r: FieldRule): String? {
        var s = raw
        if (r.stripTags) s = s.replace(TAG, "")
        if (s.contains('&')) s = s.replace(AMP, "&").replace(QUOT, "\"").replace(APOS, "'").replace(NBSP, " ")
        r.before?.let { b -> s = s.substringBefore(b) }
        r.replace.forEach { (from, to) -> s = s.replace(from, to) }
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

        val value = r.thenPath?.let { p ->
            runCatching {
                val fixed = raw.replace("\\u0022", "\"")
                JsonPath.text(AppJson.parseToJsonElement(fixed), p)
            }.getOrNull()
        } ?: raw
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
        val seed = vars() + extraVars(song.extra) + mapOf(
            "songId" to song.id,
            // 大部分源的 id 带 `源名:` 前缀，取流时要的是裸 id；给个变量省得每处写 replace
            "songIdBare" to song.id.substringAfter(':'),
            "extra" to song.extra,
        )
        // 前置请求（歌曲宝：详情页里才有 play_id），失败就当这首歌取不到
        val prep = if (s.prepare == null) emptyMap() else {
            runCatching { runStep(s.prepare, seed) }.getOrElse { e ->
                YLog.w(LOG, "$id 前置请求失败（${song.title}）：${e.message}")
                return@io null
            }
        }
        val base = seed + prep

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
            sign = st.sign, body = st.body, contentType = st.contentType,
        )
        val got = st.take.mapNotNull { (k, r) ->
            extractFrom(body, r)?.takeIf { it.isNotBlank() }?.let { k to it }
        }.toMap()
        // 少一个值，后面模板里那句 ${p.x} 就填不出来；在这里报清楚，比在 fill() 里报「变量没定义」好查
        val missing = st.take.keys - got.keys
        if (missing.isNotEmpty()) throw Fails.schema("$id 前置请求缺字段：${missing.joinToString(",")}")
        return got.mapKeys { "p.${it.key}" }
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
    ): String {
        val resp = callRaw(urlTpl, method, params, headers, raw, ctx, sign, body, contentType)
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
    ): Resp {
        val base = fill(urlTpl, ctx)
        val builder = base.toHttpUrlOrNull()
            ?: throw Fails.schema("$id 的 URL 拼不出来：$base")

        val filled = LinkedHashMap<String, String>()
        params.forEach { (k, v) -> filled[k] = fill(v, ctx) }
        // 签名：先把 add 里要补的参数（timestamp 之类）填进来，再算，最后把结果当成普通参数加回去。
        // 顺序要紧——签名本身不能参与摘要，否则永远算不出服务器认的值。
        if (sign != null) {
            sign.add.forEach { (k, v) -> filled[k] = fill(v, ctx) }
            filled[sign.param] = Signs.digest(sign, filled, builder.encodedPath)
        }

        val url = builder.newBuilder().apply {
            filled.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build().toString()

        val hs = LinkedHashMap(headers.mapValues { (_, v) -> fill(v, ctx) })
        // 引导取到的 Cookie 拼到每个请求上；配置自己写了 Cookie 就以配置为准（那是登录态，不能被覆盖）
        bootCookie?.let { if (hs.keys.none { k -> k.equals("Cookie", ignoreCase = true) }) hs["Cookie"] = it }
        return decodeResp(fetch(url, hs, raw, requestBodyOf(body, contentType, ctx)))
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
    ): RequestBody? {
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

    /** 一行候选数据。三种站点形态收敛到这一层，上面的取值逻辑就不用各写一遍。 */
    private sealed interface Row {
        class Json(val el: JsonElement) : Row
        class Regex(val m: MatchResult) : Row
        class Dom(val el: Element) : Row
    }

    private companion object {
        const val LOG = "decl"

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
