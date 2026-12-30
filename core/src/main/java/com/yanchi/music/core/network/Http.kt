package com.yanchi.music.core.network

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.Fails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

object Http {
    const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .dns(Ipv4FirstDns)
            .addInterceptor(ConcurrencyInterceptor)
            .addInterceptor(PacingInterceptor)
            .addInterceptor(DefaultHeaders)
            .addInterceptor(CookieInjector)
            .build()
    }

    /** 不带默认 UA 的裸客户端：部分源（咪咕/酷我）要求伪装成它们自己的 App 客户端 */
    val rawClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .dns(Ipv4FirstDns)
            .addInterceptor(ConcurrencyInterceptor)
            .addInterceptor(PacingInterceptor)
            .addInterceptor(CookieInjector)
            .build()
    }

    /** host -> (cookie, 取到时刻)。登录态一小时内基本不变，没必要每个请求都翻一遍 prefs */
    private val cookieCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    private const val COOKIE_TTL_MS = 5 * 60 * 1000L

    private fun cachedCookie(host: String): String? {
        val e = cookieCache[host] ?: return null
        return if (System.currentTimeMillis() - e.second < COOKIE_TTL_MS) e.first else null
    }

    private fun putCachedCookie(host: String, cookie: String) {
        cookieCache[host] = cookie to System.currentTimeMillis()
    }

    /** 登录/退出后调用：丢了缓存才会重新读 prefs，否则新登录态要等 5 分钟才生效 */
    fun invalidateCookieCache() = cookieCache.clear()

    /**
     * 把内嵌浏览器登录抓来的 Cookie 按域名自动带进请求。
     *
     * 之前登录只把 Cookie 存进 [CookieStore]，没有任何源去读它——登录等于白登。
     * 这里统一注入：请求自己没写 Cookie 时补上该域名的登录态，源不需要逐个改。
     */
    private object CookieInjector : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            if (req.header("Cookie") != null) return chain.proceed(req)
            val host = req.url.host
            val hit = cachedCookie(host)
            val cookie = hit ?: CookieStore.cookieFor(host)
            if (cookie.isNullOrBlank()) return chain.proceed(req)
            if (hit == null) {
                // 只在真正去 prefs 里取的那一次打日志：以前每个请求都打，一秒能刷 8 条
                putCachedCookie(host, cookie)
                YLog.i("http", "注入 Cookie -> $host (${cookie.length} 字符)")
            }
            val resp = chain.proceed(req.newBuilder().header("Cookie", cookie).build())
            // 续期就在这一步：站点在有效期内会重新下发会话 Cookie（抖音 sid_guard、
            // B站 SESSDATA 都是这么续的）。接住它并回写，本地这份才不会「登录那一刻冻结」。
            val fresh = resp.headers("Set-Cookie")
            if (fresh.isNotEmpty() && CookieStore.merge(host, fresh)) {
                val names = fresh.joinToString(",") { it.substringBefore('=') }
                YLog.i("http", "Set-Cookie 已续期 -> $host ($names)")
            }
            return resp
        }
    }

    private object DefaultHeaders : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val inReq = chain.request()
            val req = inReq.newBuilder().apply {
                // 配置里写死的 UA 优先：夸克网盘要自己的客户端 UA，被这里覆盖会直接 403
                if (inReq.header("User-Agent") == null) header("User-Agent", UA)
                if (inReq.header("Accept") == null) header("Accept", "*/*")
                if (inReq.header("Accept-Language") == null) header("Accept-Language", "zh-CN,zh;q=0.9")
            }.build()
            return chain.proceed(req)
        }
    }

    // ── 统一调用出口（B9）──────────────────────────────────────────
    // 从 0.17.3 起业务代码里不再出现 `Request.Builder()`：
    // 源内走 HttpSource.text/post/fetch，C 档（Range / 响应头 / 302 / 流式）走这里的 call()。

    private val variants = java.util.concurrent.ConcurrentHashMap<String, OkHttpClient>()

    /** followRedirects=false 单独一个 client；newBuilder() 共享连接池，不多吃内存 */
    private fun clientFor(raw: Boolean, followRedirects: Boolean): OkHttpClient {
        if (!raw && followRedirects) return client
        return variants.getOrPut("$raw/$followRedirects") {
            val base = if (raw) rawClient else client
            if (followRedirects) base
            else base.newBuilder().followRedirects(false).followSslRedirects(false).build()
        }
    }

    /** 建一次请求。**别再手搭 builder**：GET 传 body=null，POST 传 body。 */
    fun newCall(
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: RequestBody? = null,
        raw: Boolean = false,
        followRedirects: Boolean = true,
    ): Call = newCallWith(clientFor(raw, followRedirects), url, headers, body)

    /** 用指定 client 建请求（`NodeProbe` 那种自带短超时的专用 client 走这条）。 */
    fun newCallWith(
        c: OkHttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: RequestBody? = null,
    ): Call {
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        if (body != null) b.post(body) else b.get()
        return c.newCall(b.build())
    }

    /**
     * 节点探活专用 client：探测要给「能不能播」让路，所以超时压到 1.5s。
     * 原来定义在 `NodeProbe` 里、用 `client.newBuilder()` 克隆，fire-and-forget 场景够用。
     */
    val probeClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(1_500, TimeUnit.MILLISECONDS)
            .readTimeout(1_500, TimeUnit.MILLISECONDS)
            .callTimeout(1_800, TimeUnit.MILLISECONDS)
            .build()
    }

    /** 网页抓取（热搜词、页面解析）用：读超时 15s。原来 HotWords 每次抓都 newBuilder 克隆一份，白建连接池 */
    val looseClient: OkHttpClient by lazy {
        client.newBuilder().readTimeout(15, TimeUnit.SECONDS).build()
    }

    /** 取流探测（jbsou 这类）用：读超时 30s，基于 rawClient —— 这些站点不吃默认 UA */
    val longClient: OkHttpClient by lazy {
        rawClient.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
    }

    /**
     * C 档统一出口：Range、读响应头、拦 302、拿字节流都在这里，业务只写「怎么读」。
     *
     * ```
     * val xml  = Http.call(url, headers) { it.body.string() }
     * val code = Http.call(url, followRedirects = false) { it.code }
     * ```
     *
     * 网络失败统一抛 `Fails.network`；HTTP 非 2xx 不在这里判——C 档本来就要自己看状态码。
     */
    suspend fun <T> call(
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: RequestBody? = null,
        raw: Boolean = false,
        followRedirects: Boolean = true,
        block: (Response) -> T,
    ): T = withContext(Dispatchers.IO) {
        val resp = try {
            newCall(url, headers, body, raw, followRedirects).execute()
        } catch (e: IOException) {
            throw Fails.network("网络不通：${e.message ?: e::class.java.simpleName}")
        }
        resp.use(block)
    }
}
