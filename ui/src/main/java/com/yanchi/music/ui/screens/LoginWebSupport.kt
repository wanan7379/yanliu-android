package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebSettings
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import com.yanchi.music.core.log.YLog

internal const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/134.0.0.0 Safari/537.36"

internal const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/120.0.0.0 Mobile Safari/537.36"

/**
 * 抖音进登录页前先过一趟的同源纯文本页。
 *
 * 要抹 localStorage 只能在**同 origin** 的文档里跑 JS，而 `about:blank` 不算同源。
 * robots.txt 是纯文本、不跑站点脚本，正好当一次性「清场纸」：在这里删完身份键再进登录页，
 * 登录页开局就不会带着常驻签名页留下的移动设备身份。
 */
internal const val CLEAN_PAGE = "https://www.douyin.com/robots.txt"

/**
 * 抖音会话 cookie 可能出现的 path。删 cookie 只作用于完全相同的 (domain, path)，
 * 不知道 path 就只能按常见值挨个删，光删 `Path=/` 会漏。
 */
internal val SID_PATHS = listOf(
    "/", "/jingxuan", "/follow", "/discover", "/hot", "/search", "/video",
    "/user", "/live", "/share", "/recommend",
)

/**
 * 抖音「会话簇」：进登录页时清掉，设备标识（ttwid / s_v_web_id / __ac_nonce / UIFID /
 * bd_ticket_guard_*）一个都不动。
 *
 * 为什么要清：这些键在上一轮登录里写过一份，站点这次登录会再写一份。同名两条不同值并存时
 * `CookieManager.getCookie` 只返回其中一条，而真正发出去的请求可能带另一条 —— 真机 05:43
 * 那份日志就是 `sid_guard` 是刚签发的 427fb8、`getCookie` 读到的却是登录前的游客会话 fb62f3。
 */
internal val DOUYIN_SESSION_KEYS = listOf(
    "sessionid", "sessionid_ss", "sid_tt", "sid_guard", "sid_ucp_v1", "ssid_ucp_v1",
    "uid_tt", "uid_tt_ss", "login_time", "session_tlb_tag",
    "passport_auth_status", "passport_auth_status_ss", "passport_auth_mix_state",
    "passport_assist_user", "passport_csrf_token", "passport_csrf_token_default",
    "passport_mfa_token", "x_tt_token", "web_sign_token", "n_mh", "d_ticket",
)


/**
 * 网页控制台里不值得占日志行的模式。
 *
 * 只有「WebView 里必然失败、且与登录无关」的才收进来：
 *  - chrome-extension:// —— 页面脚本在探浏览器扩展，内嵌 WebView 没有扩展，必然报
 *  - net::ERR_UNKNOWN_URL_SCHEME —— 同一批探测的另一半表现
 * 真错误一个都不滤：CSP 拦截、MIME 拒绝、脚本异常照旧打进日志。
 */
private val CONSOLE_NOISE = listOf(
    "cannot load chrome-extension://",
    "chrome-extension://",
    "net::ERR_UNKNOWN_URL_SCHEME",
)

internal fun isConsoleNoise(msg: String): Boolean =
    CONSOLE_NOISE.any { msg.contains(it, ignoreCase = true) }
@SuppressLint("SetJavaScriptEnabled")
/**
 * 把主文档里的 viewport meta 删掉再交给 WebView。
 *
 * 只为一件事：`width=device-width` 会让 1200px 宽的桌面版式按手机宽排版，
 * 主容器高度算成 0，屏幕整片黑（咪咕 v5 实测：主容器 1050x0、页高=视口高）。
 * 删掉这一行，WebView 回到「默认宽视口 + 整页缩放」，也就是系统浏览器打开 PC 版的样子。
 *
 * 任何一步失败都返回 null，让 WebView 走原始请求——改写是加分项，不能变成新的故障点。
 */
internal fun stripViewportMeta(url: String): WebResourceResponse? {
    val conn = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull()
    if (conn == null) {
        YLog.w("login", "改写中止：连接创建失败 $url")
        return null
    }
    return try {
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = true
        // 这个函数只在 scaleToFit 的源上走（咪咕 PC 版 / Apple 登录页），它们默认就是桌面 UA。
        // 不能从 WebSettings 读：那是 UI 线程独占的对象。
        conn.setRequestProperty("User-Agent", DESKTOP_UA)
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
        runCatching { CookieManager.getInstance().getCookie(url) }
            .getOrNull()?.takeIf { it.isNotBlank() }
            ?.let { conn.setRequestProperty("Cookie", it) }
        val code = runCatching { conn.responseCode }.getOrElse { -1 }
        if (code != 200) {
            YLog.w("login", "改写中止：HTTP $code $url")
            return null
        }
        if (conn.contentType?.startsWith("text/html") != true) {
            YLog.w("login", "改写中止：不是 HTML（${conn.contentType}）")
            return null
        }
        val bytes = conn.inputStream.use { stream ->
            val enc = conn.contentEncoding.orEmpty().lowercase()
            if (enc.contains("gzip")) GZIPInputStream(stream).readBytes() else stream.readBytes()
        }
        val html = String(bytes, Charsets.UTF_8)
        if (!html.contains("viewport", ignoreCase = true)) {
            YLog.w("login", "改写中止：正文里没有 viewport 字样")
            return null
        }
        val stripped = html.replace(
            Regex("<meta[^>]*name=[\"']viewport[\"'][^>]*>", RegexOption.IGNORE_CASE),
            "",
        )
        YLog.i("login", "主文档已改写：删掉 viewport meta（原 ${html.length} 字符）")
        WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(stripped.toByteArray(Charsets.UTF_8)))
    } catch (t: Throwable) {
        YLog.w("login", "主文档改写失败，退回原始请求：${t.message}")
        null
    } finally {
        runCatching { conn.disconnect() }
    }
}
/** 登录页要改窗口的 softInputMode，得拿到真正的 Activity */
internal fun android.content.Context.findLoginActivity(): android.app.Activity? {
    var c = this
    while (c is android.content.ContextWrapper) {
        if (c is android.app.Activity) return c
        c = c.baseContext
    }
    return null
}
