package com.yanchi.music.data.social

import com.yanchi.music.core.network.Http

/**
 * 图片弹幕那张 PNG 的下载。
 *
 * 以前这段在 `MvOverlays` 里：界面自己 `HttpURLConnection`、自己拼了一个
 * 「Pixel 7 + Chrome 120」的 UA、自己写死 `Referer: https://www.bilibili.com/`。
 * 三个问题：
 * 1. 界面层直接打内容站 CDN —— 用户口径是「所有内容源都经过中间层」；
 * 2. 那个 UA 跟 App 真正在用的不是同一个（`Http` 的 UA 可被用户切成桌面端）；
 * 3. 超时、代理、错误文案各写一份，改一处漏一处。
 *
 * 现在只留「哪个域名要什么 Referer」这一条站点知识，其余交给 `Http`。
 * B 站 CDN（`hdslb.com`）对裸请求回 403，所以它是唯一有特例的域名。
 */
object DanmakuImage {

    /** 下载一张弹幕图；失败返回 null（调用方退回文字弹幕，不抛） */
    suspend fun bytes(url: String): ByteArray? = runCatching {
        Http.call(url, headersFor(url)) { it.body.bytes() }
    }.getOrNull()

    private fun headersFor(url: String): Map<String, String> = when {
        // B 站图床必须带自己的 Referer，否则 403
        url.contains("hdslb.com") -> mapOf("Referer" to "https://www.bilibili.com/")
        else -> emptyMap()
    }
}
