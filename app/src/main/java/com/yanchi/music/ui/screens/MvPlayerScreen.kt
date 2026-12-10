package com.yanchi.music.ui.screens

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.player.PlaybackHeaders

/**
 * MV 播放页。
 *
 * 这里**故意不复用后台播放器的 MediaSession**：那条链路只有音频输出口，
 * 视频画面传不进单独的 ExoPlayer 实例里；而且 MV 是一次性的，退出就该释放。
 * 所以这一页自己 new 一个 ExoPlayer + PlayerView，请求头沿用 PlaybackHeaders 的快照（B 站 CDN 认 Referer/UA）。
 *
 * 直链来源：B 站 playurl 的 fnval=16（dash）。高清档（720P/1080P）在这里是**音视频两路**，
 * 所以这一页用 MergingMediaSource 把 video + audio 合成一条；只有老视频退化成 durl 单文件时才单路。
 * 之前只用 fnval=1 的 durl，音视频虽合一但最高 360P —— 这是"登录了还是 360p"的真因，不是登录没生效。
 */
@OptIn(UnstableApi::class)
@Composable
fun MvPlayerScreen(
    mv: MvItem,
    url: String?,
    /** dash 的音轨；非空就要和视频合流 */
    audioUrl: String? = null,
    quality: String = "",
    /** 这份 dash 里能选的其它档位；空就不显示画质按钮（抖音直链只有一档） */
    variants: List<com.yanchi.music.data.model.MvVariant> = emptyList(),
    loading: Boolean,
    onClose: () -> Unit,
    onPickQuality: (com.yanchi.music.data.model.MvVariant) -> Unit = {},
    /** 切档后这条播不动：交回 VM 退回上一档，别让画面停在黑屏 */
    onQualityFailed: () -> Unit = {},
) {
    val context = LocalContext.current
    var player by remember(mv.id) { mutableStateOf<ExoPlayer?>(null) }
    var playWhenReady by remember(mv.id) { mutableStateOf(true) }
    var positionTick by remember(mv.id) { mutableIntStateOf(0) }
    var qualitySheet by remember(mv.id) { mutableStateOf(false) }

    LaunchedEffect(mv.id, url, audioUrl) {
        if (url == null) return@LaunchedEffect
        // 切画质会把 url 换掉、这条 effect 重跑，先把旧的放掉并记住播放位置，否则从 0 重来还漏一个实例
        val resumeMs = player?.currentPosition ?: 0L
        player?.release()
        player = null
        val mediaFactory = DefaultMediaSourceFactory(context).setDataSourceFactory(
            DefaultDataSource.Factory(context, PlaybackHeaders.createHttpFactory())
        )
        val videoSource = mediaFactory.createMediaSource(MediaItem.fromUri(url))
        // dash 的音轨必须一起喂进去，否则合流出来的视频是静音的
        val source = if (audioUrl.isNullOrBlank()) {
            videoSource
        } else {
            MergingMediaSource(videoSource, mediaFactory.createMediaSource(MediaItem.fromUri(audioUrl)))
        }
        val exo = ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaFactory)
            .build()
            .apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true,
                )
                setMediaSource(source)
                prepare()
                playWhenReady = true
                play()
                if (resumeMs > 0) seekTo(resumeMs)
            }
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // 外部（缓冲、系统打断）改了播放态，图标跟着走，别和真实状态对不上
                playWhenReady = isPlaying
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                YLog.w("mv", "解码/取流失败 ${error.errorCodeName}: ${error.message}")
                // 换档失败要退回原来那档；初始就失败由 VM 判断有没有可退的
                onQualityFailed()
            }
        })
        player = exo
        YLog.i("mv", "视频页开播 ${mv.id} 视频+${if (audioUrl.isNullOrBlank()) "单路" else "音轨合流"}")
    }

    DisposableEffect(mv.id) {
        onDispose {
            player?.release()
            player = null
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        player?.let { exo ->
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setPlayer(exo)
                    }
                },
                update = { view -> view.setPlayer(exo) },
            )
            // 点画面切播放/暂停，和视频站一个手感
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable {
                        playWhenReady = !playWhenReady
                        exo.playWhenReady = playWhenReady
                        positionTick++
                    },
            )
        }

        if (url == null || loading) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = if (loading) "正在取这支 MV 的直链…" else "直链还没到手",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }

        // 顶部标题条：黑底半透明，免得压在亮画面上看不清
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x99000000))
                .statusBarsPadding()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "关闭", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = mv.title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = mv.author + " · " + quality.ifBlank { "B 站" },
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (variants.size > 1) {
                Box {
                    Text(
                        text = quality.ifBlank { "画质" },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x33FFFFFF))
                            .clickable { qualitySheet = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                    DropdownMenu(
                        expanded = qualitySheet,
                        onDismissRequest = { qualitySheet = false },
                    ) {
                        variants.forEach { v ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        v.label + if (v.label == quality) " · 当前" else "",
                                        fontSize = 13.sp,
                                    )
                                },
                                onClick = {
                                    qualitySheet = false
                                    if (v.label != quality) onPickQuality(v)
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            IconButton(
                onClick = {
                    player?.let {
                        playWhenReady = !playWhenReady
                        it.playWhenReady = playWhenReady
                        positionTick++
                    }
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    if (playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playWhenReady) "暂停" else "播放",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
        }
    }
}
