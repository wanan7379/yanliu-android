package com.yanchi.music.data.source

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.source.SourceFail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * 所有网络源的基类。
 *
 * 存在的意义只有一个：把「切线程 + 建请求 + 判 HTTP + 读 body + 报错分层」这几件
 * 每个源都要重抄一遍的事收在一处。新接一个源时，源里只剩「URL 怎么拼、JSON 怎么读」：
 *
 * ```
 * class FooSource : HttpSource() {
 *     override val id = "foo"
 *     override val displayName = "Foo"
 *     override val spec = SourceSpec(id, displayName, setOf(MediaKind.Song))
 *     override suspend fun search(q: String, limit: Int): List<Song> = io {
 *         val body = text("https://foo.example/search?q=$q")
 *         ...解析...
 *     }
 * }
 * ```
 *
 * [text] / [post] / [jsonText] 抛出来的一定是 [SourceFail]（网络 / HTTP 状态 / 空 body / 解析分开报），
 * 上层 `Fails.guard` 才有东西可分层；源里不要再各自 `throw IOException("HTTP $resp.code")`。
 */
abstract class HttpSource : MusicSource {

    /** 切 IO 线程。源的 suspend 方法里包一层，别在 UI 线程上碰网络。 */
    protected suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    /**
     * GET 一个 URL 拿字符串。
     *
     * @param headers 额外请求头（Referer / UA / Cookie 之类）
     * @param raw 走不带默认 UA 的 [Http.rawClient]（咪咕、酷我这类要伪装自家客户端的源）
     */
    protected suspend fun text(
        url: String,
        headers: Map<String, String> = emptyMap(),
        raw: Boolean = false,
    ): String = request(url, headers, raw, null)

    /** POST 表单 / JSON。 */
    protected suspend fun post(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        contentType: String = "application/x-www-form-urlencoded",
        raw: Boolean = false,
    ): String = request(url, headers, raw, body.toRequestBody(contentType.toMediaType()))

    private suspend fun request(
        url: String,
        headers: Map<String, String>,
        raw: Boolean,
        body: RequestBody?,
    ): String = io {
        val call = Http.newCall(url, headers, body, raw = raw)
        val resp = try {
            call.execute()
        } catch (e: IOException) {
            throw Fails.network("网络不通：${e.message ?: e::class.java.simpleName}")
        }
        resp.use {
            if (!it.isSuccessful) throw Fails.http(id, it.code, it.body.string())
            val text = it.body.string()
            if (text.isBlank()) throw Fails.schema("$id 返回了空 body")
            text
        }
    }

    /** 一次请求的原始结果。HTTP 非 2xx 不抛——B 档（-352 / 404 / 412）各有各的处理。 */
    class Resp internal constructor(
        val code: Int,
        /** 原始字节。`ResponseBody.string()` 只能读一次，所以这里一律先落成字节，字符串按需解。 */
        val bytes: ByteArray,
        val headers: okhttp3.Headers,
        val url: String,
    ) {
        val ok: Boolean get() = code in 200..299

        /**
         * 文本视角，按 UTF-8 解。
         *
         * 每次访问都新解一遍：大 body 上别反复取（真要反复读，先自己拿 [bytes] 存一份）。
         * 加密响应（咪咕那种）走 [bytes]，别先当字符串解一次、再从字符串转回字节——信息已经丢了。
         */
        val body: String get() = String(bytes, Charsets.UTF_8)
        fun header(name: String): String? = headers[name]
    }

    /**
     * 要自己看状态码 / 响应头时用这个：`text()` 是「失败即抛」，[fetch] 是「原样交给你判」。
     *
     * 网络层失败仍抛 [Fails.network]；HTTP 状态码和空 body 一律不判。
     */
    protected suspend fun fetch(
        url: String,
        headers: Map<String, String> = emptyMap(),
        raw: Boolean = false,
        body: RequestBody? = null,
    ): Resp = io {
        val call = Http.newCall(url, headers, body, raw = raw)
        val resp = try {
            call.execute()
        } catch (e: IOException) {
            throw Fails.network("网络不通：${e.message ?: e::class.java.simpleName}")
        }
        resp.use { Resp(it.code, it.body.bytes(), it.headers, it.request.url.toString()) }
    }


    /**
     * GET 一个页面并解析成 DOM。
     *
     * 有些源没有 JSON 接口，只能抓 HTML / 读服务端渲染的 SPA（放屁网、歌曲宝、音乐岛这几个就是）。
     * 它们的数据出口和其它源完全一样（`search` 给 `List<Song>`、`resolveStream` 给 `StreamInfo`），
     * 不同的是「怎么取、怎么读页面」。取页面这件事收在这里，源里只写选择器：
     *
     * ```
     * override suspend fun search(q: String, limit: Int): List<Song> = io {
     *     val doc = html("$home/search?q=$q", headers(), raw = true)
     *     doc.select("li.song").mapNotNull { row -> ... }   // 只写页面结构，不碰请求
     * }
     * ```
     *
     * 页面被风控（登录墙 / 验证页）时 [text] 给的是 200 + 空壳 HTML，靠选择器读不到东西，
     * 源里判 `select(...)` 为空就抛 `Fails.schema(...)`，和 JSON 源一样落进 Schema 那一栏。
     */
    protected suspend fun html(
        url: String,
        headers: Map<String, String> = emptyMap(),
        raw: Boolean = false,
    ): Document = Jsoup.parse(text(url, headers, raw))

    /** 拿 JSON 文本并解析；解析失败按 schema 类错误报。 */
    protected suspend fun jsonText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        raw: Boolean = false,
    ): JsonElement = io {
        val body = text(url, headers, raw)
        try {
            AppJson.parseToJsonElement(body)
        } catch (e: Throwable) {
            throw Fails.schema("$id JSON 结构和预期不一样", e)
        }
    }
}
