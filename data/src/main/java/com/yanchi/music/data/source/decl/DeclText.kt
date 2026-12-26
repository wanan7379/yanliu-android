package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.model.Song
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.util.Base64

/**
 * 配置语言的**取值层**：模板填充、行切分、字段加工、时长解析。
 *
 * 这一层是纯函数，不碰网络、不碰状态、不碰 Android——所以它能被 JVM 单测直接打，
 * 也是整个声明式框架里唯一「改错了会静默少几条结果」的地方（路径写歪、正则不中、
 * 加工管道顺序错），单独拎出来是为了能给它写死用例。
 *
 * 所有方法都带 [sourceId]：只用于报错文案和日志前缀。以前这些错误都报 `decl`，
 * 真机上分不清是哪个源，现在每条都能落到具体源。
 */
internal object DeclText {

    // ---------------- 模板 ----------------

    /**
     * 填模板：`${name}`、`${name:path}`、`${name:q}`。
     *
     * 变量缺失**直接抛 `Fails.schema`**——宁可让配置错误立刻现形，也不发一个
     * `${br}` 还留在 URL 里的畸形请求（那种请求会 200 回一个空列表，最难查）。
     */
    fun fill(tpl: String, ctx: Map<String, String>, sourceId: String): String =
        TPL.replace(tpl) { m ->
            val v = ctx[m.groupValues[1]]
                ?: throw Fails.schema("$sourceId 的配置引用了没定义的变量 \${${m.groupValues[1]}}")
            when (val mode = m.groupValues[2]) {
                "", "raw" -> v
                // 塞进 URL 路径段的关键词：`另类/独立` 里的斜杠不编码会多切一层，站点直接 404
                "path" -> URLEncoder.encode(v, "UTF-8").replace("+", "%20")
                // 自己拼 query 时用（params 走 addQueryParameter，不需要）
                "q", "query" -> URLEncoder.encode(v, "UTF-8")
                else -> throw Fails.schema("$sourceId 的变量修饰符 :$mode 不认识（只认 path / q）")
            }
        }

    /** 模板填充的宽容版：变量没定义就原样留着，别让一个可选字段把整次搜索炸掉 */
    fun fillSoft(tpl: String, ctx: Map<String, String>, sourceId: String): String =
        if (!tpl.contains("\${")) tpl
        else runCatching { fill(tpl, ctx, sourceId) }.getOrElse { tpl }

    // ---------------- 行 ----------------

    /** 一行候选数据。三种站点形态收敛到这一层，上面的取值逻辑就不用各写一遍。 */
    sealed interface Row {
        class Json(val el: JsonElement) : Row
        class Regex(val m: MatchResult) : Row
        class Dom(val el: Element) : Row
    }

    /** 把响应体切成一行一行（json 路径 / 正则块 / dom 选择器），search 和 albums 共用 */
    fun rowsIn(body: String, s: SearchConfig, sourceId: String): List<Row> = when {
        s.listPaths.isNotEmpty() -> {
            // 多组同构条目按配置顺序拼起来；某一组缺失就当它空，不因为少一组把整页丢掉
            val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(body) }
            s.listPaths.flatMap { path ->
                (JsonPath.pick(root, path) as? JsonArray)?.map { Row.Json(it) } ?: emptyList()
            }
        }
        s.listPath != null -> {
            val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(body) }
            val arr = JsonPath.pick(root, s.listPath) as? JsonArray ?: emptyList()
            arr.map { Row.Json(it) }
        }
        s.regexItems != null -> regexRows(body, s, sourceId)
        s.domItems != null -> Jsoup.parse(body).select(s.domItems).map { Row.Dom(it) }
        else -> emptyList()
    }

    /**
     * 配置了 `filter` 就按那条规则筛行。
     *
     * 只对 json 行生效：正则行和 dom 行没有路径可查，原样放行（那种站本来也不会混排）。
     * 筛完一条不剩时打一行日志——这通常是规则写窄了，而不是站点真空了。
     */
    fun filterRows(rows: List<Row>, s: SearchConfig, sourceId: String): List<Row> {
        val f = s.filter ?: return rows
        val kept = rows.filter { row ->
            val json = (row as? Row.Json)?.el ?: return@filter true
            f.accept(JsonPath.text(json, f.path))
        }
        if (kept.size != rows.size) YLog.i(logOf(sourceId), "$sourceId 过滤 ${f.path} -> ${kept.size}/${rows.size} 条")
        if (kept.isEmpty() && rows.isNotEmpty()) {
            YLog.w(logOf(sourceId), "$sourceId 过滤后一条不剩（${f.path} 的取值可能变了）")
        }
        return kept
    }

    fun regexRows(body: String, s: SearchConfig, sourceId: String): List<Row> {
        val opts = buildSet {
            if (s.regexDotall) add(RegexOption.DOT_MATCHES_ALL)
            if (s.regexMultiLine) add(RegexOption.MULTILINE)
        }
        val re = runCatching { Regex(s.regexItems!!, opts) }
            .getOrElse { throw Fails.schema("$sourceId 的 regex.items 写错了：${it.message}") }
        return re.findAll(body).map { Row.Regex(it) }.toList()
    }

    /** 按字段名取一个值：`rawOf` 取原始串，再用该字段的规则加工（[mapSong] 也走这条） */
    fun fieldOf(row: Row, s: SearchConfig, key: String, sourceId: String): String? =
        s.fields[key]?.let { r -> r.fixed ?: rawOf(row, r)?.let { clean(it, r, sourceId) } ?: r.default }

    // ---------------- 行 → Song ----------------

    fun mapSong(
        row: Row,
        s: SearchConfig,
        sourceId: String,
        ctx: Map<String, String> = emptyMap(),
    ): Song? {
        val f = s.fields

        fun value(key: String): String? {
            val rule = f[key] ?: return null
            // `fixed` 也填模板：蜻蜓的节目行里没有频道名/封面，那两个值在频道详情那份响应里，
            // 靠 `${info.name}` / `${info.cover}` 引进来
            rule.fixed?.let { fx ->
                // 填完模板照样过一遍加工（`${info.cover}` 还得 http→https、去 `!200` 尾巴）
                val v = fillSoft(fx, ctx, sourceId)
                return clean(v, rule, sourceId) ?: v
            }
            val raw = rawOf(row, rule) ?: return rule.default
            return clean(raw, rule, sourceId) ?: rule.default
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
                r.fixed?.let { fillSoft(it, ctx, sourceId) }
                    ?: rawOf(row, r)?.let { clean(it, r, sourceId) }.orEmpty()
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
            sourceId = sourceId,
            title = title,
            artist = value("artist").orEmpty(),
            album = value("album").orEmpty(),
            coverUrl = cover,
            durationMs = dur,
            extra = extra,
            paid = paidRaw == "1" || paidRaw.equals("true", ignoreCase = true),
        )
    }

    fun rawOf(row: Row, r: FieldRule): String? = when (row) {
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

    /** JSON 行取值：带 `join` 就让 `[*]` 整列拼起来（千千的「周杰伦、方文山」），否则按原样取第一个命中 */
    fun jsonValue(el: JsonElement, r: FieldRule): String? {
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

    // ---------------- 加工管道 ----------------

    /** 取到原始串之后的加工管道：pattern → stripTags → 实体 → before → replace → trim → prefix */
    fun clean(raw: String, r: FieldRule, sourceId: String): String? {
        var s = raw

        r.pattern?.let { p ->
            s = runCatching { Regex(p).find(s)?.groupValues?.getOrNull(1) }
                .getOrNull() ?: return null
        }
        return polish(s, r, sourceId)
    }

    /** [clean] 的后半段：标签、实体、截断、替换、解码、trim、前缀。step 的取值也走这一套 */
    fun polish(raw: String, r: FieldRule, sourceId: String): String? {
        var s = raw
        if (r.stripTags) s = s.replace(TAG, "")
        // 荔枝的主播名长这样：`薯仔]]>&#x1f954;<![CDATA[`——XML 的 CDATA 边界没被切干净，
        // 后面还跟着 HTML 数字实体。以前这些卡没人聚到一起看，乱码就一直躺在列表里；
        // 名字是给人看的字段，这类边界标记一律剥掉、数字实体解成真正的字符。
        if (s.contains("CDATA") || s.contains("]]>")) s = s.replace("<![CDATA[", "").replace("]]>", "")
        if (s.contains("&#")) s = decodeNumEntities(s)
        if (s.contains('&')) s = s.replace(AMP, "&").replace(QUOT, "\"").replace(APOS, "'").replace(NBSP, " ")
        r.before?.let { b -> s = s.substringBefore(b) }
        r.replace.forEach { (from, to) -> s = s.replace(from, to) }
        // 字段级解码放在 replace 之后：站点先把 '#'/'%' 换进 base64 串里躲扫描，
        // 换字用 `replace` 表达，这里只管解（歌曲客 / 歌曲海的 window.mp3_extra_url）
        r.decode?.let { d -> s = decodeField(s, d, sourceId) ?: return null }
        r.thenPattern?.let { p ->
            s = runCatching { Regex(p).find(s)?.groupValues?.getOrNull(1) }.getOrNull() ?: return null
        }
        if (r.trim) s = s.trim()
        if (s.isEmpty()) return null
        return r.prefix + s + r.suffix
    }

    /** `&#x1f954;` / `&#128512;` 这类数字实体解回字符；非法码点原样留着，不吞内容 */
    private val NUM_ENTITY = Regex("&#(x?)([0-9a-fA-F]+);")

    private fun decodeNumEntities(raw: String): String = NUM_ENTITY.replace(raw) { m ->
        val hex = m.groupValues[1].isNotEmpty()
        val cp = runCatching {
            if (hex) m.groupValues[2].toInt(16) else m.groupValues[2].toInt()
        }.getOrNull()
        if (cp == null || cp <= 0 || cp > 0x10FFFF) m.value else String(Character.toChars(cp))
    }

    /** 字段级解码，白名单只有 base64：先按标准字母表试，不中再按 URL-safe 试 */
    fun decodeField(raw: String, decode: String, sourceId: String): String? {
        val kind = decode.lowercase()
        if (kind != "base64") throw Fails.schema("$sourceId 不认识的字段 decode：$decode")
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
     * 从一整段响应里按 [FieldRule] 取一个值——`search` 的字段规则借给「前置请求 / 歌词」用。
     *
     * 三种入口都认：`pattern` 正则分组、`selector` jsoup、`path` JSON。
     * `thenPath` 是第二层：上一段结果是 JSON 文本（`window.appData = JSON.parse('…')` 那种），
     * 先把 `\u0022` 还原成引号，再按路径进去。
     */
    fun extractFrom(body: String, r: FieldRule, sourceId: String): String? {
        val raw = when {
            r.fixed != null -> return polish(r.fixed, r, sourceId)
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
        return polish(value, r, sourceId) ?: r.default
    }

    // ---------------- 时长 ----------------

    fun toMillis(v: String, unit: String?): Long = when (unit ?: "sec") {
        "ms" -> v.toLongOrNull() ?: 0L
        "mmss" -> mmss(v)
        else -> ((v.toDoubleOrNull() ?: 0.0) * 1000).toLong()
    }

    /** "03:45" / "1:02:06" / "225" → 毫秒 */
    fun mmss(v: String): Long {
        val parts = v.trim().split(':')
        if (parts.size < 2) return ((parts.firstOrNull()?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
        val h = if (parts.size >= 3) parts[0].toLongOrNull() ?: 0L else 0L
        val m = (if (parts.size >= 3) parts[1] else parts[0]).toLongOrNull() ?: 0L
        val sec = (if (parts.size >= 3) parts[2] else parts[1]).toDoubleOrNull() ?: 0.0
        return (h * 3600 + m * 60) * 1000 + (sec * 1000).toLong()
    }

    /**
     * 从一段 HTML 里按选择器取纯文本（`a|b` 依次试，先命中的算）。
     *
     * `<br>` 换成换行再取文本：LRC 是按行解析的，整段挤成一行只有第一句会显示。
     */
    fun selectText(html: String, selectors: String): String? {
        val doc = Jsoup.parse(html)
        for (sel in selectors.split('|')) {
            val el = doc.selectFirst(sel.trim()) ?: continue
            val text = Jsoup.parse(el.html().replace(BR, "\n")).body().wholeText()
                .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            if (text.isNotEmpty()) return text
        }
        return null
    }

    /** `md5uuid` 变量用：取 md5 十六进制串 */
    fun md5(s: String): String =
        java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun logOf(sourceId: String) = "decl/$sourceId"

    /** 只认 `${name}` / `${extra.hq}`；不认裸 `$name`，免得和 URL 里真实的 $ 打架 */
    private val TPL = Regex("""\$\{([\w.]+)(?::(\w+))?\}""")

    private val TAG = Regex("<[^>]+>")
    private val BR = Regex("(?i)<br\\s*/?>")
    private const val AMP = "&amp;"
    private const val QUOT = "&quot;"
    private const val APOS = "&#39;"
    private const val NBSP = "&nbsp;"
}
