package com.yanchi.music.core.auth

import android.content.Context
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 进登录页之前先问一句「这个账号还在不在」。
 *
 * 起因：懒人听书的登录页没有「已登录就跳首页」的逻辑，账号明明还活着，
 * 每次点进去都还是那张账号密码表单，看着像掉线。既然如此就由 App 自己判：
 * 用 [CookieStore] 里存的 Cookie 打一次 [LoginSpec.probePath]，
 * 返回里有 nickname/userId 就开首页，没有才开登录页。
 *
 * 只读自己的 Cookie、只发一个 GET，不碰账号密码，也不替站点做登录。
 */
object LoginGate {

    suspend fun resolve(context: Context, spec: LoginSpec): LoginSpec = withContext(Dispatchers.IO) {
        val home = spec.homeUrl
        val probe = spec.probePath
        if (home.isNullOrBlank() || probe.isNullOrBlank()) return@withContext spec
        CookieStore.init(context)
        val cookie = CookieStore.cookieFor(spec.cookieHost)
        if (cookie.isNullOrBlank()) {
            YLog.i("login", "${spec.sourceId} 还没存过 Cookie，直接开登录页")
            return@withContext spec
        }
        val body = runCatching {
            val base = spec.cookieHost.trimEnd('/')
            val conn = URL("$base/$probe").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = 8000
                conn.readTimeout = 10000
                conn.setRequestProperty("User-Agent", spec.probeUa())
                conn.setRequestProperty("Cookie", cookie)
                conn.setRequestProperty("Referer", base + "/")
                conn.setRequestProperty("Accept", "application/json, text/plain, */*")
                conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } finally {
                conn.disconnect()
            }
        }.getOrElse {
            YLog.w("login", "${spec.sourceId} 登录态探针失败: ${it.message}")
            null
        }
        val signedIn = body != null &&
            (body.contains("\"nickname\"") || body.contains("\"userId\"") || body.contains("\"isLogin\":true"))
        YLog.i(
            "login",
            "${spec.sourceId} 登录态探针 -> " + if (signedIn) "已登录，开首页 $home" else "未登录，开登录页",
        )
        if (signedIn) spec.copy(loginUrl = home) else spec
    }

    private fun LoginSpec.probeUa(): String =
        "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"
}
