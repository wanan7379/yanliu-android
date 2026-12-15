package com.yanchi.music.core.auth

import java.net.HttpURLConnection
import java.net.URL

/**
 * 懒人听书的账号/搜索探针。
 *
 * 为什么从登录屏里搬出来：这两条只服务一个源，却和 WebView 生命周期、UI 状态搅在
 * 一个 1,177 行的文件里（B8）。现在屏幕只按 `LoginSpec.postSaveAccountProbe` 决定要不要调，
 * 具体探什么、怎么解释响应，全在站点自己的文件里。
 *
 * 为什么放 App 里打而不是猜：`/ajax/search` 未登录一律 485、站点没有公开结构文档，
 * 与其照猜，不如让真机把原始响应摆出来 —— 参数名 `keyWord`（大写 W）就是这么试出来的。
 */
object LrtsProbe {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"

    private fun get(pathWithQuery: String, cookie: String?): String {
        if (cookie.isNullOrBlank()) return "没有 Cookie，探针没法打"
        val conn = runCatching {
            (URL("https://m.lrts.me/" + pathWithQuery).openConnection() as HttpURLConnection)
        }.getOrNull() ?: return "探针建连失败"
        return runCatching {
            conn.requestMethod = "GET"
            conn.connectTimeout = 12000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Cookie", cookie)
            conn.setRequestProperty("Referer", "https://m.lrts.me/")
            conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrElse { "探针异常: ${it.message}" }.also { runCatching { conn.disconnect() } }
    }

    /** 服务器认不认这份登录态：返回昵称 + 打码手机号就说明认 */
    fun who(cookie: String?): String {
        val raw = get("ajax/getUserInfo", cookie)
        return runCatching {
            val o = org.json.JSONObject(raw)
            val nick = o.optString("nickname")
            if (nick.isBlank()) {
                "账号探针：未登录（${o.optString("msg")}）"
            } else {
                "账号探针：已登录 · " + nick + " · " + o.optString("phone")
            }
        }.getOrElse { ("账号探针：" + raw).take(160) }
    }

    /** 搜索探针：参数名是 keyWord；只拎总数 + 前三本书，不丢一坨 JSON 给人看 */
    fun search(cookie: String?, keyword: String = "鬼吹灯"): String {
        val raw = get("ajax/search?keyWord=" + java.net.URLEncoder.encode(keyword, "UTF-8"), cookie)
        return runCatching {
            val o = org.json.JSONObject(raw)
            val data = o.optJSONObject("data")
                ?: return@runCatching ("搜索探针：data=null（apiStatus=" + o.optInt("apiStatus") + "）")
            val books = data.optJSONObject("bookResult")
            val list = books?.optJSONArray("list")
            val sb = StringBuilder("搜索探针(keyWord=$keyword)：共 ")
            sb.append(books?.optInt("count")).append(" 本")
            val n = minOf(3, list?.length() ?: 0)
            if (n > 0) sb.append("；前三本：")
            for (i in 0 until n) {
                val it = list!!.getJSONObject(i)
                if (i > 0) sb.append(" / ")
                sb.append(it.optString("name")).append("（").append(it.optString("author"))
                    .append("，").append(it.optInt("sections")).append("集）")
            }
            sb.toString()
        }.getOrElse { ("搜索探针：" + raw).take(220) }
    }
}
