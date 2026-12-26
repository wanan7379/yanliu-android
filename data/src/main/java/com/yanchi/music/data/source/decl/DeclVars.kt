package com.yanchi.music.data.source.decl

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.UUID
import kotlin.random.Random

/**
 * 变量表：一次请求要用的所有 `${...}` 从这儿出。
 *
 * 四路来源，优先级从低到高（后面的覆盖前面的）：
 * 1. `vars` 里写死的常量（[stable] 只算一次，所以 `md5uuid` 整个会话是同一个值）；
 * 2. `rand:a-b` 每次现算（要的是「每请求不同」，算一次就失去意义）；
 * 3. `boot` 取回来的值（[bootVars]）；
 * 4. `cookieVars` 每次现读 `CookieStore`——登录/登出必须立刻生效，不能缓存。
 *
 * 外加内建 `ms` / `now` / `nowSec`：一次请求内只取一次钟，免得 timestamp 和签名跨秒
 * （那是最难查的一类 403）。
 *
 * 引导（[boot] 段）本身要发请求，所以这里只持一个 `step` 闭包，不持网络对象——
 * 否则变量表和请求层互相引用，构造顺序会成环。
 */
internal class DeclVars(
    private val cfg: SourceConfig,
    private val id: String,
    /** 跑 `boot` 那一步：给 (步骤, 上下文) 要响应体。由 `DeclarativeSource` 接到请求层 */
    private val step: suspend (StepSpec, Map<String, String>) -> String,
) {

    private val log: String get() = "decl/$id"

    private val bootLock = Mutex()

    /** `boot` 取到的值；null = 还没跑过（也用于「本来就没有 boot 段」） */
    @Volatile
    private var bootVars: Map<String, String>? = null

    /** 要拼进每个请求的 Cookie（已含 `名=值`） */
    @Volatile
    var cookie: String? = null
        private set

    /** boot 里声明成请求头的那几个值（`{ "X-Token": "sess" }`），和 [cookie] 一样只注入一次 */
    @Volatile
    var headers: Map<String, String> = emptyMap()
        private set

    /**
     * 第一次联网前把 `boot` 跑一遍，只跑一次。
     *
     * 煎饼搜这类站：首页是壳页，真正的 Cookie 由页面 JS 写进 document.cookie，
     * 不先取一次，后面每个请求都只能拿到那 494 字节。
     */
    suspend fun ensure() {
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
            val body = runCatching { step(st, ctx) }.getOrElse { e ->
                // 引导失败不要写进 bootVars：下一次进源还能再试一遍
                YLog.w(log, "$id 引导失败：${e.message}")
                return
            }
            val got = st.take.mapValues { (_, r) -> DeclText.extractFrom(body, r, id).orEmpty() }
            bootVars = got
            b.cookie?.let { name ->
                got[name]?.takeIf { it.isNotBlank() }?.let { cookie = it }
            }
            if (b.header.isNotEmpty()) {
                headers = b.header.mapNotNull { (hName, key) ->
                    got[key]?.takeIf { it.isNotBlank() }?.let { hName to it }
                }.toMap()
            }
            YLog.i(log, "$id 引导完成：${got.entries.joinToString(",") { "${it.key}=${it.value.take(24)}" }}")
        }
    }

    /** `vars` 里不带 `rand:` 的那批，只算一次 */
    private val stable: Map<String, String> by lazy {
        cfg.vars
            .filterValues { !it.startsWith("rand:") }
            .mapValues { (_, v) -> generate(v) }
    }

    /** 一次请求的完整变量表 */
    fun vars(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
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

    /** 搜索 / 卡片共用的上下文变量 */
    fun ctxFor(word: String, page: Int, size: Int): Map<String, String> = vars() + mapOf(
        "keyword" to word,
        "page" to page.toString(),
        "page1" to (page + 1).toString(),
        "offset" to (page * size).toString(),
        "size" to size.toString(),
    )

    fun cookieVarOf(rule: CookieVar): String {
        val raw = runCatching { CookieStore.cookieFor(rule.domain) }.getOrNull().orEmpty()
        val picked = if (rule.pattern.isNullOrBlank()) raw else runCatching {
            Regex(rule.pattern).find(raw)?.groupValues?.getOrNull(rule.group)
        }.getOrNull().orEmpty()
        val trimmed = picked.trim().let { s ->
            rule.trimStart?.let { s.trimStart(*it.toCharArray()) } ?: s
        }
        return trimmed.ifBlank { rule.default }
    }

    fun generate(spec: String): String = when {
        spec == "md5uuid" -> DeclText.md5(UUID.randomUUID().toString())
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
     * 曲目上下文：取流、歌词、详情共用一份。
     *
     * 曾各自拼一份，结果 `lyric()` 那份漏了 `songIdBare`，qq 歌词写了 `${songIdBare}` 就
     * 整条链「引用了没定义的变量」静默变 null——10 首歌全没歌词，界面上只显示「暂无歌词」。
     * 以后加变量只改这里。
     */
    fun songVars(song: Song): Map<String, String> = extraVars(song.extra) + mapOf(
        "songId" to song.id,
        // 大部分源的 id 带 `源名:` 前缀，取流/歌词要的是裸 id
        "songIdBare" to song.id.substringAfter(':'),
        "title" to song.title,
        "artist" to song.artist,
        "durationMs" to song.durationMs.toString(),
        "extra" to song.extra,
    )

    /**
     * 把 `extra` 里的 JSON 摊平成 `${extra.hq}` 这种变量。
     *
     * 只摊一层：`{"sq":"…","hq":"…"}` 够用，套娃的载荷说明这个源该留 Kotlin。
     * 解析不了就当没有——extra 也可能是旧源的单串。
     */
    fun extraVars(extra: String): Map<String, String> {
        if (!extra.trimStart().startsWith("{")) return emptyMap()
        val obj = runCatching {
            com.yanchi.music.core.json.AppJson.parseToJsonElement(extra).jsonObject
        }.getOrNull() ?: return emptyMap()
        return obj.entries.mapNotNull { (k, v) ->
            (v as? JsonPrimitive)?.contentOrNull?.let { "extra.$k" to it }
        }.toMap()
    }
}
