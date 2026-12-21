package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.HttpSource
import kotlinx.serialization.json.JsonArray
import java.security.MessageDigest
import java.util.UUID
import kotlin.random.Random
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 用一份 [SourceConfig] 跑起来的通用源。它自己不知道酷我和咪咕有什么区别，
 * 只知道「拼 URL → 发请求 → 按路径取字段」。
 *
 * 三件事它必须自己扛，配置表达不了的：
 * 1) **变量**：`${page}` `${keyword}` `${br}` 这些占位符。声明在 `vars` 里的
 *    （`md5uuid` / `uuid` / `rand:1000-9999`）按需生成；`rand:` 每次请求重算，
 *    其余整个进程只生成一次（酷我的 devid 要跨请求一致）。
 * 2) **音质降级链**：按 [Quality.rank] 跳过比用户偏好更高的档，然后一档一档往下试。
 * 3) **失败分层**：仍走 [Fails]，和手写源落进同一套 UI 文案，不另开一套。
 *
 * 变量缺失直接抛 [FailKind.Schema]——宁可让配置错误在日志里立刻现形，
 * 也不发一个 `${br}` 还在 URL 里的畸形请求，那样排查起来更费时间。
 */
class DeclarativeSource(private val cfg: SourceConfig) : HttpSource() {

    override val id = cfg.id
    override val displayName = cfg.displayName
    override val spec = cfg.spec()
    override val kinds = cfg.kinds

    override fun supportedQualities(): List<Quality> = cfg.qualities

    /**
     * 歌词暂时不进配置：各家歌词接口一半是 LRC 一半是 JSON 数组，还要处理翻译/逐字，
     * 硬塞进配置只会变成一堆条件分支。需要歌词的源仍旧写 Kotlin 覆盖它。
     * 酷我本来就没接歌词，行为与手写版一致。
     */
    override suspend fun lyric(song: Song): String? = null

    /** 稳定变量：整个进程只算一次（devid 这类要做会话标识的） */
    private val stable: Map<String, String> by lazy {
        cfg.vars
            .filterValues { !it.startsWith("rand:") }
            .mapValues { (_, v) -> generate(v) }
    }

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = io {
        val s = cfg.search
        val ctx = vars() + mapOf(
            "keyword" to keyword,
            "page" to page.toString(),
            "size" to size.toString(),
        )
        val body = call(s.url, s.method, s.params, s.headers, s.raw, ctx)
        val root = Fails.guard(FailKind.Schema) { AppJson.parseToJsonElement(body) }
        val list = JsonPath.pick(root, s.listPath) as? JsonArray
            ?: return@io emptyList()
        list.mapNotNull { row -> mapSong(row, s, ctx) }
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = io {
        val s = cfg.stream ?: return@io null
        val base = vars() + mapOf(
            "songId" to song.id,
            "extra" to song.extra,
        )

        for (tier in orderedTiers(s.tiers, preferred)) {
            // tier 自己的参数可能引用 base 里的变量；合并后再去填 search.params 里的 ${br}
            val combined = base + tier.params.mapValues { (_, v) -> fill(v, base) }
            val body = runCatching { call(s.url, s.method, s.params, s.headers, s.raw, combined) }
                .getOrElse { e ->
                    YLog.w(LOG, "$id 取流 ${tier.params} 失败，降一档：${e.message}")
                    null
                } ?: continue

            val url = runCatching {
                val root = AppJson.parseToJsonElement(body)
                JsonPath.text(root, s.urlPath)
            }.getOrNull()

            if (url.isNullOrBlank()) continue

            return@io StreamInfo(
                url = url,
                quality = tier.quality,
                sizeBytes = 0L,
                format = tier.format,
            )
        }
        null
    }

    // ---- 内部 ----

    /** 每次请求的变量表：稳定变量 + 重新掷的随机数 */
    private fun vars(): Map<String, String> {
        val out = LinkedHashMap(stable)
        cfg.vars.forEach { (k, v) ->
            if (v.startsWith("rand:")) out[k] = generate(v)
        }
        return out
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

    private suspend fun call(
        urlTpl: String,
        method: String,
        params: Map<String, String>,
        headers: Map<String, String>,
        raw: Boolean,
        ctx: Map<String, String>,
    ): String {
        val base = fill(urlTpl, ctx)
        val builder = base.toHttpUrlOrNull()
            ?: throw Fails.schema("$id 的 URL 拼不出来：$base")
        val url = builder.newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, fill(v, ctx)) }
        }.build().toString()

        val hs = headers.mapValues { (_, v) -> fill(v, ctx) }
        return if (method == "POST") post(url, "", hs, raw = raw) else text(url, hs, raw)
    }

    private fun mapSong(row: kotlinx.serialization.json.JsonElement, s: SearchConfig, ctx: Map<String, String>): Song? {
        val f = s.fields
        val rid = JsonPath.text(row, f["id"]) ?: return null
        val title = JsonPath.text(row, f["title"]) ?: return null

        val dur = JsonPath.text(row, f["duration"])?.toDoubleOrNull()?.let {
            if (s.durationUnit == "ms") it.toLong() else (it * 1000).toLong()
        } ?: 0L

        val rel = JsonPath.text(row, f["cover"])
        val cover = if (rel != null && !rel.startsWith("http")) {
            s.coverBase?.takeIf { it.isNotBlank() }
                ?.let { it.trimEnd('/') + "/" + rel.trimStart('/') }
        } else {
            rel
        }

        val paidRaw = JsonPath.text(row, f["paid"])

        return Song(
            id = rid,
            sourceId = id,
            title = title,
            artist = JsonPath.text(row, f["artist"]).orEmpty(),
            album = JsonPath.text(row, f["album"]).orEmpty(),
            coverUrl = cover,
            durationMs = dur,
            extra = JsonPath.text(row, f["extra"]).orEmpty(),
            paid = paidRaw == "1" || paidRaw.equals("true", ignoreCase = true),
        )
    }

    /** 按 rank 过滤掉比偏好更高的档；配置顺序就是尝试顺序 */
    private fun orderedTiers(tiers: List<Tier>, preferred: Quality): List<Tier> =
        tiers.filter { it.quality.rank <= preferred.rank }.ifEmpty { tiers.takeLast(1) }

    private fun fill(tpl: String, ctx: Map<String, String>): String =
        TPL.replace(tpl) { m ->
            ctx[m.groupValues[1]]
                ?: throw Fails.schema("$id 的配置引用了没定义的变量 \${${m.groupValues[1]}}")
        }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val LOG = "decl"

        /** 只认 `${name}`；不认裸 `$name`，免得和 URL 里真实的 $ 打架 */
        val TPL = Regex("""\$\{(\w+)\}""")
    }
}
