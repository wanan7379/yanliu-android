package com.yanchi.music.core.network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.source.SourceFail
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference

class HttpTest {

    private lateinit var server: HttpServer
    private var base = ""
    private var savedBaseInterval = 0L
    private var savedSlowInterval = 0L

    private val lastUserAgent = AtomicReference<String?>()
    private val lastAccept = AtomicReference<String?>()
    private val lastAcceptLanguage = AtomicReference<String?>()
    private val lastBody = AtomicReference<String?>()

    @Before
    fun setUp() {
        savedBaseInterval = HostGate.baseIntervalMs
        savedSlowInterval = HostGate.slowIntervalMs
        HostGate.baseIntervalMs = 0L
        HostGate.slowIntervalMs = 0L
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> handle(ex) }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
        HostGate.baseIntervalMs = savedBaseInterval
        HostGate.slowIntervalMs = savedSlowInterval
    }

    private fun handle(ex: HttpExchange) {
        lastUserAgent.set(ex.requestHeaders.getFirst("User-Agent"))
        lastAccept.set(ex.requestHeaders.getFirst("Accept"))
        lastAcceptLanguage.set(ex.requestHeaders.getFirst("Accept-Language"))
        lastBody.set(ex.requestBody.readBytes().decodeToString())
        when (ex.requestURI.path) {
            "/redirect" -> {
                ex.responseHeaders.add("Location", "/echo")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            "/error" -> respond(ex, 500, "boom")
            else -> respond(ex, 200, "ok-${ex.requestMethod}")
        }
    }

    private fun respond(ex: HttpExchange, code: Int, text: String) {
        val bytes = text.toByteArray()
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `newCall_拼出GET请求与自定义头`() {
        val call = Http.newCall(
            "https://example.com/path?q=1",
            headers = mapOf("X-Test" to "1"),
        )
        val req = call.request()
        assertEquals("GET", req.method)
        assertEquals("https://example.com/path?q=1", req.url.toString())
        assertEquals("1", req.header("X-Test"))
    }

    @Test
    fun `newCall_拼出POST表单体`() {
        val body = FormBody.Builder().add("a", "1").add("b", "2").build()
        val call = Http.newCall("https://example.com/submit", body = body)
        val req = call.request()
        assertEquals("POST", req.method)
        val written = req.body ?: error("POST 应带请求体")
        val buf = Buffer()
        written.writeTo(buf)
        assertEquals("a=1&b=2", buf.readUtf8())
        assertEquals("application/x-www-form-urlencoded", written.contentType()?.toString()?.substringBefore(';'))
    }

    @Test
    fun `所有客户端都接入IPv4优先DNS`() {
        assertSame(Ipv4FirstDns, Http.client.dns)
        assertSame(Ipv4FirstDns, Http.rawClient.dns)
        assertSame(Ipv4FirstDns, Http.probeClient.dns)
        assertSame(Ipv4FirstDns, Http.looseClient.dns)
        assertSame(Ipv4FirstDns, Http.longClient.dns)
    }

    @Test
    fun `Ipv4FirstDns_把A记录排在AAAA前_且保留族内顺序`() {
        val v6a = InetAddress.getByName("2001:db8::1")
        val v6b = InetAddress.getByName("2001:db8::2")
        val v4a = InetAddress.getByName("192.0.2.1")
        val v4b = InetAddress.getByName("192.0.2.2")
        assertEquals(
            listOf(v4a, v4b, v6a, v6b),
            Ipv4FirstDns.order(listOf(v6a, v6b, v4a, v4b)),
        )
        assertEquals(listOf(v6a, v6b), Ipv4FirstDns.order(listOf(v6a, v6b)))
        assertEquals(listOf(v4a), Ipv4FirstDns.order(listOf(v4a)))
        assertTrue(Ipv4FirstDns.order(emptyList()).isEmpty())
    }

    @Test
    fun `默认请求补齐UA与Accept系列头`() = runBlocking {
        val text = Http.call("$base/echo") { it.body.string() }
        assertEquals("ok-GET", text)
        assertEquals(Http.UA, lastUserAgent.get())
        assertEquals("*/*", lastAccept.get())
        assertEquals("zh-CN,zh;q=0.9", lastAcceptLanguage.get())
    }

    @Test
    fun `rawClient不注入桌面UA`() = runBlocking {
        val text = Http.call("$base/echo", raw = true) { it.body.string() }
        assertEquals("ok-GET", text)
        assertNotEquals(Http.UA, lastUserAgent.get())
    }

    @Test
    fun `POST请求体被服务端收到`() = runBlocking {
        val body = FormBody.Builder().add("k", "v").build()
        val text = Http.call("$base/echo", body = body) { it.body.string() }
        assertEquals("ok-POST", text)
        assertEquals("k=v", lastBody.get())
    }

    @Test
    fun `默认跟随重定向_关闭后返回302`() = runBlocking {
        val code = Http.call("$base/redirect") { it.code }
        assertEquals(200, code)
        val noFollow = Http.call("$base/redirect", followRedirects = false) { it.code }
        assertEquals(302, noFollow)
    }

    @Test
    fun `非2xx状态码原样返回不抛异常`() = runBlocking {
        val (code, body) = Http.call("$base/error") { it.code to it.body.string() }
        assertEquals(500, code)
        assertEquals("boom", body)
    }

    @Test
    fun `网络失败统一归一为网络类SourceFail`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val err = runCatching {
            Http.call("http://127.0.0.1:$port/") { it.body.string() }
        }.exceptionOrNull()
        assertTrue(err is SourceFail)
        err as SourceFail
        assertEquals(FailKind.Network, err.kind)
        assertTrue(err.detail.startsWith("网络不通"))
    }
}
