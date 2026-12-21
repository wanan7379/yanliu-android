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
 * 一个源的**声明式**描述：只写「URL 怎么拼、header 长什么样、字段藏在哪个路径」，
 * 不写一行 Kotlin。
 *
 * 存在的理由只有一个：源失效九成是 URL 变了、参数名变了、JSON 字段挪了。
 * 这部分以前必须改 .kt、重编译、整包重发；现在改一个 JSON，重启就生效
 * （外置配置放在 `filesDir/sources/` 下，同 id 整份替换内置那份）。
 *
 * **不试图覆盖全部源**。需要签名的（抖音 a_bogus、B 站 WBI、懒人听书现签）、
 * 要解析 HTML 的、要做多步跳转的，仍旧写 Kotlin —— 硬塞进来只会让配置变成一门
 * 谁都看不懂的 DSL。这里的边界就划在「一次请求 + 一次取字段」。
 */
data class SourceConfig(
    val schema: Int,
    val id: String,
    val displayName: String,
    val group: String,
    val note: String,
    val probeUrl: String?,
    val musicdlClient: String?,
    val login: Boolean,
    val kinds: Set<MediaKind>,
    val qualities: List<Quality>,
    /** 配置里声明的变量生成方式，见 [DeclarativeSource] 的 vars 说明 */
    val vars: Map<String, String>,
    val search: SearchConfig,
    val stream: StreamConfig?,
) {
    fun spec(): SourceSpec = SourceSpec(
        id = id,
        displayName = displayName,
        kinds = kinds,
        group = group,
        note = note,
        musicdlClient = musicdlClient,
        probeUrl = probeUrl,
        login = login,
    )
}

/**
 * 搜索一个关键词。只支持「一次 HTTP + 从某个数组里按字段名取列」。
 *
 * @param listPath 结果数组的路径，如 `data.resultList`，支持 `a.b[0].c`
 * @param fields   语义字段 → 路径映射。路径可用 `|` 给多个候选，取第一个非空的。
 *                 认的键：id / title / artist / album / cover / duration / extra / paid
 * @param coverBase 封面是相对路径时拼在前面的域名
 * @param durationUnit 时长单位，`s`（默认，会 ×1000）或 `ms`
 */
data class SearchConfig(
    val url: String,
    val method: String,
    val params: Map<String, String>,
    val headers: Map<String, String>,
    val raw: Boolean,
    val listPath: String,
    val fields: Map<String, String>,
    val coverBase: String?,
    val durationUnit: String,
)

/**
 * 取可播放直链。`tiers` 是按音质从高到低排的降级链，每档可以带自己的参数（酷我的 br）。
 * 解析时按 [Quality.rank] 跳过比用户偏好更高的档位，和手写源里的 `when (preferred.rank)` 等价。
 */
data class StreamConfig(
    val url: String,
    val method: String,
    val params: Map<String, String>,
    val headers: Map<String, String>,
    val raw: Boolean,
    val urlPath: String,
    val tiers: List<Tier>,
)

data class Tier(
    val params: Map<String, String>,
    val quality: Quality,
    val format: String,
)

/** 把 JSON 文本读成 [SourceConfig]。只认 schema=1，其余直接报错，不猜。 */
object SourceConfigParser {

    const val SCHEMA = 1

    fun parse(text: String): SourceConfig {
        val o = AppJson.parseToJsonElement(text).jsonObject
        val schema = o.str("schema")?.toIntOrNull() ?: SCHEMA
        require(schema == SCHEMA) { "schema=$schema 不认识，当前只认 $SCHEMA" }

        val id = o.str("id")?.trim().orEmpty()
        require(id.isNotEmpty()) { "缺 id" }
        require(id.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "id 只允许字母数字下划线：$id" }
        val name = o.str("displayName")?.trim().takeUnless { it.isNullOrEmpty() } ?: id

        return SourceConfig(
            schema = schema,
            id = id,
            displayName = name,
            group = o.str("group") ?: SourceSpec.GROUP_AGGREGATE,
            note = o.str("note").orEmpty(),
            probeUrl = o.str("probeUrl"),
            musicdlClient = o.str("musicdlClient"),
            login = o.str("login")?.toBooleanStrictOrNull() ?: false,
            kinds = o.strList("kinds")
                .mapNotNull { runCatching { MediaKind.valueOf(it.uppercase()) }.getOrNull() }
                .toSet()
                .ifEmpty { setOf(MediaKind.AUDIO) },
            qualities = o.strList("qualities")
                .mapNotNull { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                .ifEmpty { Quality.fallbackChain },
            vars = o.map("vars"),
            search = parseSearch(o.obj("search") ?: error("缺 search 段")),
            stream = o.obj("stream")?.let { parseStream(it) },
        )
    }

    private fun parseSearch(o: JsonObject) = SearchConfig(
        url = o.str("url")?.takeIf { it.isNotBlank() } ?: error("search.url 缺失"),
        method = (o.str("method") ?: "GET").uppercase(),
        params = o.map("params"),
        headers = o.map("headers"),
        raw = o.str("raw")?.toBooleanStrictOrNull() ?: false,
        listPath = o.str("listPath")?.takeIf { it.isNotBlank() } ?: error("search.listPath 缺失"),
        fields = o.map("fields").also {
            require(it.containsKey("id")) { "search.fields 缺 id" }
            require(it.containsKey("title")) { "search.fields 缺 title" }
        },
        coverBase = o.str("coverBase"),
        durationUnit = (o.str("durationUnit") ?: "s").lowercase(),
    )

    private fun parseStream(o: JsonObject) = StreamConfig(
        url = o.str("url")?.takeIf { it.isNotBlank() } ?: error("stream.url 缺失"),
        method = (o.str("method") ?: "GET").uppercase(),
        params = o.map("params"),
        headers = o.map("headers"),
        raw = o.str("raw")?.toBooleanStrictOrNull() ?: false,
        urlPath = o.str("urlPath")?.takeIf { it.isNotBlank() } ?: "data.url",
        tiers = o.arr("tiers")?.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val q = t.str("quality")
                ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                ?: Quality.EXHIGH
            Tier(
                params = t.map("params"),
                quality = q,
                format = t.str("format") ?: "mp3",
            )
        }.orEmpty().ifEmpty {
            // 没写 tiers 就当「一档、用户要什么给什么」，别让配置因为少写一段就整源失效
            listOf(Tier(emptyMap(), Quality.EXHIGH, "mp3"))
        },
    )
}

/** JSON 里的路径取值。不引第三方库，就这几行。 */
object JsonPath {

    /** `data.resultList` / `a.b[0].c` / `list[2]` */
    fun pick(root: JsonElement, path: String): JsonElement? {
        var cur: JsonElement = root
        for (raw in path.split('.')) {
            val seg = raw.trim()
            if (seg.isEmpty()) continue
            val br = seg.indexOf('[')
            val key = if (br >= 0) seg.substring(0, br) else seg
            if (key.isNotEmpty()) {
                cur = (cur as? JsonObject)?.get(key) ?: return null
            }
            var pos = if (br >= 0) br else seg.length
            while (pos < seg.length) {
                val l = seg.indexOf('[', pos)
                if (l < 0) break
                val r = seg.indexOf(']', l)
                if (r < 0) return null
                val n = seg.substring(l + 1, r).trim().toIntOrNull() ?: return null
                cur = (cur as? JsonArray)?.getOrNull(n) ?: return null
                pos = r + 1
            }
        }
        return cur
    }

    /** 标量取值；`a|b|c` 依次试，返回第一个非空 */
    fun text(el: JsonElement, spec: String?): String? {
        if (spec.isNullOrBlank()) return null
        for (p in spec.split('|')) {
            val v = pick(el, p.trim()) as? JsonPrimitive ?: continue
            val s = v.contentOrNull
            if (!s.isNullOrBlank()) return s
        }
        return null
    }
}

private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
private fun JsonObject.arr(k: String): JsonArray? = this[k] as? JsonArray

private fun JsonObject.strList(k: String): List<String> =
    arr(k)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

private fun JsonObject.map(k: String): Map<String, String> =
    obj(k)?.entries
        ?.mapNotNull { (key, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { key to it } }
        ?.toMap()
        ?: emptyMap()
