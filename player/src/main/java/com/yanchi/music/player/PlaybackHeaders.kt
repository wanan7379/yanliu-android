package com.yanchi.music.player

import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource

/**
 * 播放期的请求头。B 站 CDN 会校验 UA / Referer / Cookie，少了就 403；
 * 网易云、咪咕、酷我的直链不校验，传空即可。
 *
 * 每次播放前由 PlayerHolder 写入当前曲目要带的头，DataSource 在创建时才读取，
 * 所以切歌不会串头。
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

    fun createHttpFactory(): HttpDataSource.Factory = object : HttpDataSource.Factory {
        override fun createDataSource(): HttpDataSource {
            val factory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
            val snapshot = current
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
