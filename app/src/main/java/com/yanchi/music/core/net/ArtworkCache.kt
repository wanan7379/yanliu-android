package com.yanchi.music.core.net

import android.content.Context
import android.net.Uri
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/**
 * 封面本地化。
 *
 * 为什么必须做：Media3 / SystemUI 渲染的媒体通知与锁屏卡只认「本地可读的 artworkUri」
 * 或 bitmap，给一个网络 URL 它不会去下载——表现就是通知卡上有标题没封面。
 * 所以播放前把封面拉到应用缓存目录，metadata 里给 file:// 地址。
 * 顺带解决另一个问题：通知卡没有进度条往往也伴随 timeline/metadata 不完整，
 * 这里保证 duration 与 artwork 在同一个 MediaMetadata 里齐全。
 */
object ArtworkCache {
    private fun fileFor(context: Context, url: String): File {
        val digest = MessageDigest.getInstance("MD5").digest(url.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) } + ".img"
        return File(File(context.cacheDir, "artwork"), name)
    }

    /** 已缓存就直接给，供通知侧同步取用 */
    fun cached(context: Context, url: String?): Uri? {
        if (url.isNullOrBlank() || !url.startsWith("http")) return null
        val f = fileFor(context, url)
        return if (f.isFile && f.length() > 0) Uri.fromFile(f) else null
    }

    /** 确保本地有这张图；失败返回 null（通知退回无封面，不影响播放） */
    suspend fun ensure(context: Context, url: String?): Uri? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank() || !url.startsWith("http")) return@withContext null
        cached(context, url)?.let { return@withContext it }
        val f = fileFor(context, url)
        runCatching {
            val req = Request.Builder().url(url)
                .header("User-Agent", Http.UA)
                .build()
            Http.rawClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val body = resp.body
                f.parentFile?.mkdirs()
                body.byteStream().use { input -> f.outputStream().use { out -> input.copyTo(out) } }
            }
            Uri.fromFile(f)
        }.onFailure { YLog.w("artwork", "封面缓存失败 ${url.take(60)}: ${it.message}") }
            .getOrNull()
    }
}
