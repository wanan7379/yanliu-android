package com.yanchi.music.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.yanchi.music.core.auth.CookieStore
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 播放期的 HTTP 数据源：**按每个请求自己的主机去取登录态 Cookie**。
 *
 * 为什么不用 `DefaultHttpDataSource`：它的请求头在 `createDataSource()` 时就定死了，
 * 而 Exo 建数据源的时候还不知道要拉哪个 URL（HLS 主清单、子清单、每个分片都会新建一次），
 * 于是「按主机补 Cookie」这件事根本插不进去。
 *
 * 真机现场（2026-12-28 18:37 虎牙 room=919191）：
 * ```
 * 取流 room=919191 线路 HS(45) 通过          ← 探测走 Http 工厂，按主机注入了 2306 字符 Cookie
 * 原生播放装载 hls https://hs.hls.huya.com/src/…
 * 播放出错，第 1 次自动重取流                ← Exo 裸请求，没有 Cookie
 * ```
 * 探测 200、播放 500 毫秒就错，差别就在 Cookie。B 站直播 CDN、抖音直链同理。
 *
 * 这里用 OkHttp 自己发请求：`open(dataSpec)` 时才知道最终 URL，正好按它的 host 取 Cookie，
 * 跨到分片所在的另一个 CDN 域也照样补得上。
 */
class CookieHttpDataSource(
    private val defaultHeaders: Map<String, String>,
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

    private val requestProperties = HashMap<String, String>()
    private var dataSpec: DataSpec? = null
    private var response: okhttp3.Response? = null
    private var stream: InputStream? = null
    private var uri: Uri? = null
    private var responseCode = 0
    private var responseHeaders: Map<String, List<String>> = emptyMap()
    private var bytesRemaining = 0L

    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        dataSpec = spec
        uri = spec.uri
        val url = spec.uri.toString()

        val reqBuilder = Request.Builder().url(url)
        // 固定头（UA / Referer 之类）先铺好
        defaultHeaders.forEach { (k, v) -> if (v.isNotBlank()) reqBuilder.header(k, v) }
        requestProperties.forEach { (k, v) -> reqBuilder.header(k, v) }

        // Cookie：调用方显式写了的优先，否则按**这个请求自己的主机**去登录态里取。
        // 这一行就是整个类的存在理由。
        if (reqBuilder.build().header("Cookie").isNullOrBlank()) {
            val host = spec.uri.host.orEmpty()
            val cookie = CookieStore.cookieFor(host)
            if (!cookie.isNullOrBlank()) reqBuilder.header("Cookie", cookie)
        }

        val pos = spec.position
        val len = spec.length
        val wantRange = pos > 0 || len != C.LENGTH_UNSET.toLong()
        if (wantRange) {
            val end = if (len == C.LENGTH_UNSET.toLong()) "" else (pos + len - 1).toString()
            reqBuilder.header("Range", "bytes=$pos-$end")
        }

        val call = try {
            client.newCall(reqBuilder.build()).execute()
        } catch (e: IOException) {
            throw IOException("打开 ${hostOf(url)} 失败：${e.message}", e)
        }

        response = call
        responseCode = call.code
        responseHeaders = call.headers.toMultimap()

        if (responseCode !in 200..299) {
            // 不抛 InvalidResponseCodeException：那个类的构造签名在 media3 各小版本里变过，
            // 而播放器只需要知道「这个 URL 拿到了非 2xx」。把真实码写进 message，
            // 界面红字与日志都能看到是 403 还是 404，也不影响 media3 判成 IO 类错误。
            val message = call.message
            runCatching { call.close() }
            response = null
            throw IOException("HTTP $responseCode $message（${spec.uri.host}）")
        }

        val body = call.body ?: throw IOException("HTTP $responseCode 没有响应体：$url")
        val ins = body.byteStream()
        stream = ins

        if (responseCode == 206) {
            // Content-Range: bytes <start>-<end>/<total>
            val range = call.header("Content-Range").orEmpty()
            val start = range.substringAfter("bytes ", "")
                .substringBefore("-")
                .trim()
                .toLongOrNull() ?: 0L
            val skip = pos - start
            if (skip > 0) skipFully(ins, skip, spec)
            val total = body.contentLength()
            bytesRemaining = when {
                len != C.LENGTH_UNSET.toLong() -> minOf(len, (total - skip).coerceAtLeast(0L))
                total >= 0 -> total - skip
                else -> C.LENGTH_UNSET.toLong()
            }
        } else {
            // 服务器不理 Range、回了整段：自己把前面的字节吃掉
            if (pos > 0) skipFully(ins, pos, spec)
            val total = body.contentLength()
            bytesRemaining = if (len != C.LENGTH_UNSET.toLong()) {
                if (total >= 0) minOf(len, total - pos.coerceAtMost(total)) else len
            } else {
                if (total >= 0) total - pos.coerceAtMost(total) else C.LENGTH_UNSET.toLong()
            }
            if (bytesRemaining < 0) bytesRemaining = 0
        }

        transferStarted(spec)
        return if (bytesRemaining == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        val ins = stream ?: return C.RESULT_END_OF_INPUT
        val read = ins.read(buffer, offset, toRead)
        if (read == -1) {
            if (bytesRemaining == C.LENGTH_UNSET.toLong()) return C.RESULT_END_OF_INPUT
            throw EOFException("流提前结束（还差 $bytesRemaining 字节）")
        }
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun getResponseHeaders(): Map<String, List<String>> = responseHeaders

    override fun getResponseCode(): Int = responseCode

    override fun close() {
        val wasOpen = stream != null || response != null
        try {
            stream?.close()
        } catch (_: IOException) {
        } finally {
            stream = null
        }
        try {
            response?.close()
        } catch (_: Exception) {
        } finally {
            response = null
        }
        uri = null
        dataSpec = null
        if (wasOpen) transferEnded()
    }

    override fun setRequestProperty(name: String, value: String) {
        requestProperties[name] = value
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    private fun skipFully(input: InputStream, bytes: Long, spec: DataSpec) {
        var left = bytes
        val scratch = ByteArray(4096)
        while (left > 0) {
            val read = input.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (read == -1) throw EOFException("跳到 $bytes 字节时流已经结束")
            left -= read
        }
    }

    private fun hostOf(url: String): String = runCatching { Uri.parse(url).host }.getOrNull() ?: url

    /** 工厂：每次 `createDataSource()` 都给一个新的数据源，头由它自己按 URL 决定 */
    class Factory(
        /** 传 lambda：头必须在建数据源那一刻取，不能在建工厂时就固化（换片会换头） */
        private val headers: () -> Map<String, String>,
        private val transferListener: TransferListener? = null,
    ) : HttpDataSource.Factory {

        override fun createDataSource(): HttpDataSource =
            CookieHttpDataSource(headers()).also { src ->
                transferListener?.let { src.addTransferListener(it) }
            }

        override fun setDefaultRequestProperties(
            defaultRequestProperties: Map<String, String>,
        ): HttpDataSource.Factory = this
    }

    private companion object {
        /**
         * 单独一个 client：播放器拉分片是连续的短请求，不能跟源层的限流阀共用，
         * 但读超时要给够（直播分片偶尔卡一下，15 秒足够跨过去）。
         */
        val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }
    }
}
