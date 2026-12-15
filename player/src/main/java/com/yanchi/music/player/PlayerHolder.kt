package com.yanchi.music.player

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

object PlayerHolder {
    private var controllerFuture: ListenableFuture<MediaController>? = null

    suspend fun controller(context: Context): MediaController {
        controllerFuture?.let { future ->
            if (future.isDone && !future.isCancelled) return future.get()
        }
        val appContext = context.applicationContext
        val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        controllerFuture = future
        return suspendCancellableCoroutine { cont ->
            future.addListener({
                try {
                    cont.resume(future.get())
                } catch (t: Throwable) {
                    cont.resumeWith(Result.failure(t))
                }
            }, MoreExecutors.directExecutor())
        }
    }

    fun play(
        controller: MediaController,
        url: String,
        title: String,
        artist: String,
        cover: String?,
        headers: Map<String, String> = emptyMap(),
        /** 已本地化的封面 file:// 地址：通知卡/锁屏只认这个，网络 URL 它不下载 */
        artworkUri: android.net.Uri? = null,
    ) {
        // 直链可能来自 B 站这类要校验 UA/Referer 的 CDN，头必须跟着这首歌走
        PlaybackHeaders.apply(headers)
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setArtworkUri(artworkUri ?: cover?.takeIf { it.startsWith("file") }?.let { android.net.Uri.parse(it) })
            .build()
        val item = MediaItem.Builder()
            // 离线数据回放时这里换成 assets 里的样本音频，解析器与队列全不动
            .setUri(url)
            .setMediaMetadata(metadata)
            .build()
        controller.setMediaItem(item)
        controller.prepare()
        controller.play()
    }

    fun release() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }
}
