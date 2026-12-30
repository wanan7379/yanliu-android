package com.yanchi.music.player

import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource

/**
 * 播放期的请求头。B 站 CDN 校验 UA / Referer / Cookie，少了就 403；
 * 网易云、咪咕、酷我的直链不校验，传空即可。
 * 每曲播放前由 PlayerHolder 写入，DataSource 创建时才读取，所以切歌不串头。
 */
object PlaybackHeaders {
    @Volatile
    private var current: Map<String, String> = emptyMap()

    fun apply(headers: Map<String, String>) {
        current = headers
    }

    /** 当前快照里的 UA，仅用于诊断日志 */
    fun currentUa(): String = current["User-Agent"]?.take(24) ?: "-"

    /** 当前快照里的 Referer 域，仅用于诊断日志 */
    fun currentReferer(): String = current["Referer"]?.take(28) ?: "-"

    /**
     * @param fixed 固定用这份头，**不读全局快照**。直播页自建 ExoPlayer，
     *  走全局会串味（音乐带着虎牙 Referer 去请求酷狗），故直播必须走 fixed。
     * @param withCookie 是否在**每个请求**按其自身主机补登录态 Cookie。默认关：
     *  音乐直链不校验；直播与 B 站/抖音直链必须开，见 [CookieHttpDataSource]。
     */
    fun createHttpFactory(
        fixed: Map<String, String>? = null,
        withCookie: Boolean = false,
    ): HttpDataSource.Factory {
        if (withCookie) {
            // Cookie 由数据源按每个请求自己的 URL 补，这里只给固定头；
            // 传 lambda 而不是 map：**要在真正建数据源那一刻读快照**，不能在这里就固化
            return CookieHttpDataSource.Factory(headers = { normalize(fixed ?: current) })
        }
        return object : HttpDataSource.Factory {
            override fun createDataSource(): HttpDataSource {
                // 快照必须在**建数据源时**读，不能在 createHttpFactory() 时捕获：
                // VideoEngine 的工厂整进程只建一次，头是每次换片才写入的。
                val snapshot = fixed ?: current
                val factory = DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                val ua = snapshot["User-Agent"]
                if (!ua.isNullOrBlank()) factory.setUserAgent(ua)
                val rest = snapshot.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
                if (rest.isNotEmpty()) factory.setDefaultRequestProperties(rest)
                return factory.createDataSource()
            }

            override fun setDefaultRequestProperties(
                defaultRequestProperties: Map<String, String>
            ): HttpDataSource.Factory = this
        }
    }

    /** 把快照整理成一份「UA 单独留、其余照带」的 map，给 [CookieHttpDataSource] 用 */
    private fun normalize(from: Map<String, String>): Map<String, String> {
        val ua = from["User-Agent"]
        val map = from.filterKeys { !it.equals("User-Agent", ignoreCase = true) }.toMutableMap()
        if (!ua.isNullOrBlank()) map["User-Agent"] = ua
        return map
    }
}
