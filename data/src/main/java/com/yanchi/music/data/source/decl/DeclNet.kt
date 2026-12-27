package com.yanchi.music.data.source.decl

import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.bridge.HiddenWeb
import com.yanchi.music.core.bridge.WebIdentity
import com.yanchi.music.core.crypto.WbiSign
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.source.HttpSource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 声明式源的**请求层**：把「一条配置变成一次 HTTP 调用」这件事单独拆出来。
 *
 * 它认三件配置表达不了的东西：
 * 1) **签名**：`add` 先补参数、再算摘要、再把结果当普通参数加回去；`kind=wbi` 是整条 query 替换
 *    （编码规则和 OkHttp 不同，重编一次就会让 md5 用的串和真正发出去的串不是同一个）。
 * 2) **登录态注入**：`boot` 取到的 Cookie / 头，和借来的身份 Cookie，都只在这一层拼。
 * 3) **`via`**：先原生直连（带身份池），没过才开页面截请求（[ViaSpec]）。
 *
 * 构造函数只吃「读得到当前状态」的闭包，不持源对象：`boot` 是延迟跑的，
 * Cookie 在第一次联网后才有值，传值时会把 null 定型。
 */
internal class DeclNet(
    private val id: String,
    /** 响应体解密方式：注册表里的名字，见 [Codecs] 与 [SourceConfig.decode] */
    private val decode: String?,
    /** 请求体加密方式：注册表里的名字，见 [Codecs] 与 [SourceConfig.encode] */
    private val encode: String? = null,
    /** 每次请求现读：`boot` 之后才有值 */
    private val cookie: () -> String?,
    /** 同上，`boot` 里声明成请求头的那些 */
    private val extraHeaders: () -> Map<String, String>,
) {

    private val log: String get() = "decl/$id"

    fun fill(tpl: String, ctx: Map<String, String>): String = DeclText.fill(tpl, ctx, id)

    /** 要自己看状态码时用：网络层失败抛 [Fails.network]，HTTP 码和空 body 不判 */
    suspend fun fetch(
        url: String,
        headers: Map<String, String>,
        raw: Boolean,
        body: RequestBody?,
    ): HttpSource.Resp = send(Http.newCall(url, headers, body, raw = raw))

    /** 用指定 client 发一次（flow 步骤要带 Cookie 罐） */
    suspend fun fetchWith(
        c: okhttp3.OkHttpClient,
        url: String,
        headers: Map<String, String>,
        body: RequestBody?,
    ): HttpSource.Resp = send(Http.newCallWith(c, url, headers, body))

    private fun send(req: okhttp3.Call): HttpSource.Resp {
        val resp = try {
            req.execute()
        } catch (e: java.io.IOException) {
            throw Fails.network("网络不通：${e.message ?: e::class.java.simpleName}")
        }
        return resp.use { HttpSource.Resp(it.code, it.body.bytes(), it.headers, it.request.url.toString()) }
    }

    /**
     * 主播卡 / 专辑详情这类「非搜索」的请求也吃 `retryOn` 退避。
     *
     * 起因：荔枝按接口分别风控（搜索放行、`vodapi/user` 可能 403），
     * 一次 403 就把主播页判成「没这个主播」，是把风控说成功能不存在。
     * 退避耗尽仍被拒就照实抛 `Fails.http`，不伪装成空。
     */
    suspend fun fetchWithRetry(s: SearchConfig, ctx: Map<String, String>): String {
        if (s.retryOn.isEmpty()) {
            return call(
                s.url, s.method, s.params, s.headers, s.raw, ctx,
                sign = s.sign, body = s.body, contentType = s.contentType,
                withCookie = s.cookie,
            )
        }
        var lastCode = 0
        repeat(s.retryTimes.coerceIn(1, 5)) { i ->
            val resp = callRaw(
                s.url, s.method, s.params, s.headers, s.raw, ctx, s.sign, s.body, s.contentType,
                withCookie = s.cookie,
            )
            if (resp.ok) {
                if (resp.body.isBlank()) throw Fails.schema("$id 返回了空 body")
                return resp.body
            }
            if (resp.code !in s.retryOn) throw Fails.http(id, resp.code, resp.body)
            lastCode = resp.code
            if (i < s.retryTimes - 1) {
                YLog.w(log, "$id 命中退避码 ${resp.code}，${s.retryDelayMs}ms 后重试（第 ${i + 1} 次）")
                delay(s.retryDelayMs)
            }
        }
        throw Fails.http(id, lastCode, "退避 ${s.retryTimes} 次仍被拒")
    }

    /** 发一次并要 body：非 2xx 抛 [Fails.http]，空 body 抛 [Fails.schema] */
    suspend fun call(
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
        /** 挂不挂登录态 Cookie；源里某一段「带了反而更糟」时关掉（见 [SearchConfig.cookie]） */
        withCookie: Boolean = true,
    ): String {
        val resp = callRaw(
            urlTpl, method, params, headers, raw, ctx, sign, body, contentType, bodyJson, client,
            withCookie = withCookie,
        )
        if (!resp.ok) throw Fails.http(id, resp.code, resp.body)
        if (resp.body.isBlank()) throw Fails.schema("$id 返回了空 body")
        if (probe && resp.code !in 200..299) throw Fails.http(id, resp.code, resp.body)
        return resp.body
    }

    suspend fun callRaw(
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
        /** flow 步骤传 Cookie 罐客户端；其余调用留空走默认 */
        client: okhttp3.OkHttpClient? = null,
        /** 有值就整条请求改由 WebView 代发（见 [ViaSpec]），OkHttp 完全不参与 */
        via: ViaSpec? = null,
        /** 本次请求借用谁的身份（Cookie）；配置自己写了 Cookie 就不覆盖 */
        identityCookie: String? = null,
        /** 借来的浏览器 UA；只为让请求看起来和页面一致 */
        identityUa: String? = null,
        /** 挂不挂登录态 Cookie；false = 这条请求按匿名发 */
        withCookie: Boolean = true,
    ): HttpSource.Resp {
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
                    YLog.i(log, "$id via：$host 没有登录态，直接开页")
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
                        YLog.i(log, "$id via=native 先过（没开页，${hit.bytes.size}B）")
                        return hit
                    }
                    YLog.i(log, "$id via=native 没过，退到开页面")
                }
            }
            val page = fill(via.page, ctx)
            val grabbed = HiddenWeb.grab(
                pageUrl = page,
                match = via.match,
                waitMs = via.waitMs,
                cookieHost = via.cookieHost,
                mobileUa = via.mobileUa,
                clickJs = via.click,
            ) ?: throw Fails.network(
                "$id 走 web 没取到数据：在 $page 里没截到含「${via.match}」的请求。" +
                    "常见三种原因——WebView 没就绪、页面没发这条请求（UA 选错或要登录）、" +
                    "或者这台机器的出口 IP 已被站点风控（那就不是配置的事）",
            )
            YLog.i(log, "$id via=web 拿到 ${grabbed.length}B（${via.match}）")
            return HttpSource.Resp(200, grabbed.toByteArray(Charsets.UTF_8), okhttp3.Headers.headersOf(), page)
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
                if (key.isNullOrBlank()) YLog.w(log, "wbi 没取到 mixinKey，这条请求会退化成裸 query")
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
        // 引导取到的 Cookie 拼到每个请求上；配置自己写了 Cookie 就以配置为准（那是登录态，不能被覆盖）。
        // withCookie=false 时整段不挂 —— 有些接口带登录态反而 500（QQ 搜索，实测见 SearchConfig.cookie）
        if (withCookie) {
            cookie()?.let { if (hs.keys.none { k -> k.equals("Cookie", ignoreCase = true) }) hs["Cookie"] = it }
        }
        // 引导到的登录态也可以放请求头（有些站只认头，不认 Cookie）；配置自己写了同名头就不覆盖
        extraHeaders().forEach { (name, value) ->
            if (hs.keys.none { k -> k.equals(name, ignoreCase = true) }) hs[name] = value
        }
        val reqBody = encodeBody(requestBodyOf(body, contentType, ctx, bodyJson))
        // 没指定 client 时走默认那条（带 raw 语义）；flow 才换成 Cookie 罐客户端
        val resp = if (client == null) fetch(url, hs, raw, reqBody) else fetchWith(client, url, hs, reqBody)
        return decodeResp(resp)
    }

    /**
     * 响应体解密。名字去 [Codecs] 里查，**框架不再有 `when (名字)`**。
     *
     * 明文响应照样从这儿过——codec 自带自检（咪咕看 `AB CD 01` 头或 `signature: 1`），
     * 没加密就原样返回，所以源里写一次 `decode` 不用管哪个接口加过密。
     */
    private fun decodeResp(resp: HttpSource.Resp): HttpSource.Resp {
        val codec = Codecs.get(decode)
        if (codec == null) {
            // 名字写错不能静默当成「不处理」——那样整个源会「能连上但一条数据都没有」
            if (!decode.isNullOrBlank() && !decode.equals("none", true)) {
                throw Fails.schema("$id 不认识的 decode：$decode（已注册：${Codecs.names().joinToString()}）")
            }
            return resp
        }
        val fixed = codec.decode(resp.bytes) { resp.header(it) }
        if (fixed === resp.bytes) return resp
        YLog.i(log, "$id 解密 ${resp.bytes.size}B -> ${String(fixed, Charsets.UTF_8).take(48)}")
        return HttpSource.Resp(resp.code, fixed, resp.headers, resp.url)
    }

    /**
     * 请求体加密。同样查 [Codecs]；codec 返回 null 表示「它不管请求体」，原样发。
     *
     * 整包变换（把 JSON 变成 `params=<十六进制>`）也走这里，所以 eapi 那类「不加密就不给数据」
     * 的站可以在配置里写一句 `"encode": "netease-eapi"`，不用改框架。
     */
    private fun encodeBody(body: RequestBody?): RequestBody? {
        if (body == null) return null
        val codec = Codecs.get(encode) ?: return body
        val buf = okio.Buffer()
        body.writeTo(buf)
        val out = codec.encode(buf.readByteArray()) ?: return body
        YLog.i(log, "$id 加密请求体 ${buf.size}B -> ${out.size}B（${codec.name}）")
        return out.toRequestBody(body.contentType())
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
}
