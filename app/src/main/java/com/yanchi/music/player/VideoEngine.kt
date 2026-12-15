package com.yanchi.music.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import com.yanchi.music.core.log.YLog

/**
 * 视频域唯一的 ExoPlayer 实例（0.16.2「实例所有权」）。
 *
 * 之前 feed（[com.yanchi.music.ui.screens.VideoScreen]）和全屏
 * （[com.yanchi.music.ui.screens.MvPlayerScreen]）各建一个实例，进全屏就是两套解码器、
 * 两套 `DanmakuLayer` 调度，日志里同一毫秒冒两条「轨道数=5 / 轨道数=7」。
 *
 * 现在所有权定死在这里，规矩只有三条：
 * 1. **建和释放**归本对象，页面用 `VideoEngine.instance(context)` 拿，谁也不许自己 `ExoPlayer.Builder`；
 * 2. **谁换片谁报名字**：`setSource(owner = …)` 是唯一能 `setMediaSource + prepare` 的入口，
 *    换完记下 owner，另一个页面回来时凭 `ownerOf()` 判断「片上现在挂的不是我这条」再抢回来；
 * 3. **不按页面销毁就 release**：实例活到进程结束。页面只负责把自己那个 `PlayerView` 摘掉
 *    （`setPlayer(null)`），否则两个 PlayerView 抢同一个 surface，画面会黑。
 */
@OptIn(UnstableApi::class)
object VideoEngine {

    const val OWNER_FEED = "video"
    const val OWNER_MV = "mv"

    private var exo: ExoPlayer? = null
    private var factory: DefaultMediaSourceFactory? = null
    private var owner: String? = null

    /** 全工程唯一的视频播放器；第一次调用时建，之后一律复用。 */
    fun instance(context: Context): ExoPlayer {
        exo?.let { return it }
        val ctx = context.applicationContext
        val f = DefaultMediaSourceFactory(ctx).setDataSourceFactory(
            DefaultDataSource.Factory(ctx, PlaybackHeaders.createHttpFactory())
        )
        factory = f
        val p = ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(f)
            .build()
            .apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true,
                )
                playWhenReady = false
            }
        exo = p
        // 中枢从此只认这一个；页面不再 attach/detach，免得谁先销毁就把中枢清空
        PlaybackHub.attach(p, null)
        YLog.i("engine", "建视频实例（全工程唯一），已交给 PlaybackHub")
        return p
    }

    /** 现在片上挂的是谁的片子；null = 还没 set 过。 */
    fun ownerOf(): String? = owner

    /**
     * 换片。这是整个视频域唯一允许 `setMediaSource` 的地方。
     *
     * @param owner [OWNER_FEED] / [OWNER_MV]，回来对账用
     * @param startMs 起播位置；换节点接着放传当前位置，新开一条传 0
     * @param repeatOne 视频流是单条循环（和抖音一样到底回开头），全屏页不循环
     */
    fun setSource(
        context: Context,
        owner: String,
        url: String,
        audioUrl: String?,
        headers: Map<String, String>?,
        startMs: Long,
        repeatOne: Boolean,
    ): ExoPlayer {
        val p = instance(context)
        val f = factory ?: DefaultMediaSourceFactory(context.applicationContext)
        headers?.let { PlaybackHeaders.apply(it) }
        val videoSource = f.createMediaSource(MediaItem.fromUri(url))
        val source = audioUrl?.takeIf { it.isNotBlank() }?.let { audio ->
            MergingMediaSource(videoSource, f.createMediaSource(MediaItem.fromUri(audio)))
        } ?: videoSource
        p.repeatMode = if (repeatOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.setMediaSource(source)
        p.prepare()
        if (startMs > 0L) p.seekTo(startMs)
        p.playWhenReady = true
        this.owner = owner
        YLog.i(
            "engine",
            "换片 owner=$owner 起点=${startMs}ms 循环=$repeatOne 音轨=${if (audioUrl.isNullOrBlank()) "无" else "合流"} 实例=沿用同一个",
        )
        return p
    }
}
