package com.yanchi.music.ui.screens

import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.MvStream
import com.yanchi.music.player.PlaybackHeaders
import com.yanchi.music.ui.components.PaidBadge
import com.yanchi.music.ui.theme.Palette

/**
 * 底部导航「视频」这一栏：上下滑全屏视频流，一屏一条。
 *
 * 数据由 MusicViewModel 的 loadVideo 提供：B 站综合热门先出，抖音推荐流在后面现签并入。
 * 两条来源的 id 已经去重（同 id 或同「标题|作者」）。
 *
 * 播放方式照抖音：**滑到哪一条就自己播哪一条**，不用先点开播放页。
 * 直链要现解析（B 站 playurl 1–2 秒），所以翻页时同时预取下一屏。
 */
@Composable
fun VideoScreen(
    video: List<MvItem>,
    loading: Boolean,
    error: String?,
    onOpen: (MvItem) -> Unit,
    onLoad: () -> Unit,
    onLoadMore: () -> Unit,
    /** 每条视频现解析出来的直链（VM 里按 id 缓存） */
    streams: Map<String, MvStream> = emptyMap(),
    /** 当前屏要播了，去要它的直链 */
    onNeedStream: (MvItem) -> Unit = {},
    /** 哪几条没取到直链（id -> 原因） */
    streamsError: Map<String, String> = emptyMap(),
    /** 取不到时点一下重试 */
    onRetryStream: (MvItem) -> Unit = {},
    /** 直链在播的时候坏了（403/过期），交回 VM 扔掉缓存，列表会跳过它 */
    onStreamBroken: (MvItem) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // 每次进这一栏都刷一次：列表和抖音直链都是有时效的，拿旧的播不出来
    LaunchedEffect(Unit) {
        onLoad()
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (video.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loading) {
                    CircularProgressIndicator(
                        color = Palette.Amber,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(26.dp),
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            error ?: "视频流还没取到",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "点这里重试",
                            fontSize = 13.sp,
                            color = Palette.Amber,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onLoad() }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        } else {
            VideoPagerList(
                video = video,
                streams = streams,
                streamsError = streamsError,
                onOpen = onOpen,
                onLoadMore = onLoadMore,
                onNeedStream = onNeedStream,
                onRetryStream = onRetryStream,
                onStreamBroken = onStreamBroken,
            )
        }
    }
}

/**
 * 视频流主体：一屏一条，进这一栏就播当前这条。
 * 播放器全页只建一个，跟着当前屏换片；点画面 = 暂停/播放，右下橙钮 = 进全屏播放页（那边有画质入口）。
 */
@OptIn(UnstableApi::class)
@Composable
private fun VideoPagerList(
    video: List<MvItem>,
    streams: Map<String, MvStream>,
    streamsError: Map<String, String>,
    onOpen: (MvItem) -> Unit,
    onLoadMore: () -> Unit,
    onNeedStream: (MvItem) -> Unit,
    onRetryStream: (MvItem) -> Unit,
    onStreamBroken: (MvItem) -> Unit,
) {
    val context = LocalContext.current
    val pagerState = rememberPagerState(pageCount = { video.size })
    val current = video.getOrNull(pagerState.currentPage)
    val currentStream = current?.let { streams[it.id] }
    var playing by remember { mutableStateOf(false) }
    var brokenTick by remember { mutableIntStateOf(0) }

    val player = remember {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(context).setDataSourceFactory(
                    DefaultDataSource.Factory(context, PlaybackHeaders.createHttpFactory())
                )
            )
            .build()
            .apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true,
                )
                // 单条循环，和抖音一样到底自己回到开头
                repeatMode = Player.REPEAT_MODE_ONE
                playWhenReady = true
            }
    }

    // 视频流不做后台播放：切到别的 App 一律停，回到前台且还在这条才接着放
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val streamNow = rememberUpdatedState(currentStream)
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    if (player.isPlaying) {
                        player.pause()
                        YLog.i("video", "切后台，视频流暂停")
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    if (streamNow.value != null) player.play()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayerError(error: PlaybackException) {
                YLog.w("video", "视频流这屏播不动: ${error.errorCodeName}")
                // 别停在黑屏上：标记这条坏了，随后自动滑到下一条
                brokenTick++
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(brokenTick) {
        if (brokenTick == 0) return@LaunchedEffect
        val bad = video.getOrNull(pagerState.currentPage) ?: return@LaunchedEffect
        onStreamBroken(bad)
        val next = pagerState.currentPage + 1
        if (next < video.size) {
            YLog.w("video", "跳过播不动的一条 -> 第 ${next + 1} 条")
            pagerState.animateScrollToPage(next)
        }
    }

    LaunchedEffect(pagerState.currentPage, video.size) {
        if (pagerState.currentPage >= video.size - 2) onLoadMore()
        // 一次备好当前这条和后面 3 条：B 站 playurl 一条要 1–2 秒，
        // 只备一条的话快速下滑就得干等；VM 那边限了并发 3，多要的排队/下一轮再来
        val from = pagerState.currentPage
        val to = minOf(from + 4, video.size)
        for (i in from until to) {
            video.getOrNull(i)?.let(onNeedStream)
        }
    }

    LaunchedEffect(current?.id, currentStream?.videoUrl, currentStream?.audioUrl) {
        if (currentStream == null) {
            player.pause()
        } else {
            // B 站 CDN 认 Referer/UA，抖音认自己那串，换片前先重设快照
            PlaybackHeaders.apply(currentStream.headers)
            val factory = DefaultMediaSourceFactory(context).setDataSourceFactory(
                DefaultDataSource.Factory(context, PlaybackHeaders.createHttpFactory())
            )
            val videoSource = factory.createMediaSource(MediaItem.fromUri(currentStream.videoUrl))
            val source = currentStream.audioUrl?.takeIf { it.isNotBlank() }?.let { audio ->
                MergingMediaSource(videoSource, factory.createMediaSource(MediaItem.fromUri(audio)))
            } ?: videoSource
            player.setMediaSource(source)
            player.prepare()
            player.play()
            YLog.i("video", "视频流开播 ${current?.id} (${currentStream.label})")
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // 视频层常驻在最底下，翻页时不重建 surface，少一次黑帧
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setPlayer(player)
                }
            },
            update = { view ->
                view.setPlayer(player)
                view.visibility = if (currentStream != null) View.VISIBLE else View.INVISIBLE
            },
        )

        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
        ) { index ->
            val item = video[index]
            val isCurrent = index == pagerState.currentPage
            val hasStream = streams[item.id] != null
            Box(
                Modifier
                    .fillMaxSize()
                    // 当前屏有画面时本页要透明，才不会把底下的播放器盖住
                    .background(if (isCurrent && hasStream) Color.Transparent else Color.Black)
                    .clickable {
                        if (isCurrent && hasStream) {
                            if (playing) player.pause() else player.play()
                        } else {
                            onNeedStream(item)
                        }
                    },
            ) {
                if (!isCurrent || !hasStream) {
                    AsyncImage(
                        model = item.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f)))
                }
                if (isCurrent && !hasStream) {
                    val err = streamsError[item.id]
                    if (err == null) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.align(Alignment.Center).size(24.dp),
                        )
                    } else {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "这条取不到可播地址：$err",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "点这里重试",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Palette.Amber)
                                    .clickable { onRetryStream(item) }
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.24f),
                                Color.Transparent,
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.82f),
                            )
                        )
                    )
                )
                // 暂停时给一个明显的播放标记，不然用户不知道是卡住了还是被按停了
                if (isCurrent && hasStream && !playing) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "播放",
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.35f))
                            .padding(6.dp),
                    )
                }
                Text(
                    text = item.author.ifBlank {
                        if (item.sourceId == "douyin") "抖音" else "B 站"
                    },
                    fontSize = 10.sp,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(14.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
                if (item.paid) {
                    PaidBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(14.dp),
                    )
                }
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, end = 74.dp, bottom = 20.dp)
                        .fillMaxWidth(),
                ) {
                    Text(
                        text = item.title,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${formatCount(item.playCount)} 播放 · ${formatMvDuration(item.durationMs)}",
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.66f),
                        )
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 20.dp)
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Palette.Amber)
                        .clickable { onOpen(item) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Fullscreen,
                        contentDescription = "全屏播放",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

private fun formatCount(n: Long): String = when {
    n >= 100_000_000 -> String.format("%.1f亿", n / 100_000_000.0)
    n >= 10_000 -> String.format("%.1f万", n / 10_000.0)
    n > 0 -> n.toString()
    else -> "0"
}

private fun formatMvDuration(ms: Long): String {
    if (ms <= 0L) return "--:--"
    val total = ms / 1000
    val m = total / 60
    val s = total % 60
    return if (m >= 60) String.format("%d:%02d:%02d", m / 60, m % 60, s) else String.format("%d:%02d", m, s)
}
