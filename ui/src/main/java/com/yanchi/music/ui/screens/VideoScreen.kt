package com.yanchi.music.ui.screens

import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.layout.onSizeChanged


import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.rounded.Pause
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import com.yanchi.music.ui.label
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import com.yanchi.music.core.bus.Bus
import com.yanchi.music.core.bus.Topic
import com.yanchi.music.core.bus.VideoStreamPayload
import com.yanchi.music.player.PlaybackHeaders
import com.yanchi.music.player.PlaybackHub
import com.yanchi.music.player.VideoEngine
import com.yanchi.music.ui.components.PaidBadge
import com.yanchi.music.ui.components.ThinSeekBar
import com.yanchi.music.ui.screens.mv.DanmakuLayer
import com.yanchi.music.ui.screens.mv.CommentsPanel
import com.yanchi.music.ui.screens.mv.MvSocialUi
import com.yanchi.music.ui.screens.mv.MvSocialActions
import com.yanchi.music.ui.theme.Palette
import com.yanchi.music.ui.format.formatCount
import com.yanchi.music.ui.format.formatMvDuration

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
    /** 带播放位置进全屏：从视频流点进去时把当前位置交出去，全屏页接着放 */
    onOpenAt: (MvItem, Long) -> Unit = { mv, _ -> onOpen(mv) },
    /** 每条看到哪儿了（切走/进全屏再回来接着放） */
    startPosOf: (String) -> Long = { 0L },
    onSavePos: (String, Long) -> Unit = { _, _ -> },
    /** 上次停在第几条 */
    startPage: Int = 0,
    onSavePage: (Int) -> Unit = {},
    onLoad: () -> Unit,
    onLoadMore: () -> Unit,
    /** 每条视频现解析出来的直链（VM 里按 id 缓存） */
    streams: Map<String, MvStream> = emptyMap(),
    /** 当前屏要播了，去要它的直链 */
    onNeedStream: (MvItem) -> Unit = {},
    /** 当前这条要弹幕/评论：只在真正播的那条上要，别给后面 4 条都打接口 */
    onNeedSocial: (MvItem) -> Unit = {},
    /** 哪几条没取到直链（id -> 原因） */
    streamsError: Map<String, com.yanchi.music.ui.Notice> = emptyMap(),
    /** 取不到时点一下重试 */
    onRetryStream: (MvItem) -> Unit = {},
    /** 直链在播的时候坏了（403/过期），交回 VM 扔掉缓存，列表会跳过它 */
    onStreamBroken: (MvItem) -> Unit = {},
    /** 起不来时换下一个节点，true = 换了可以接着试 */
    onFailoverStream: (MvItem) -> Boolean = { false },
    /** 此刻全屏播放页是否开着：只有从播放页回来才需要对齐它回传的位置 */
    playerOpen: Boolean = false,
    /** 这一页此刻是否真的在当前页面上（被全屏播放页/别的页面盖住就是 false）。
     *  不在页面上时一律暂停，回到前台也别接着响——这就是「进了播放页还在后台续播」的病根。 */
    active: Boolean = true,
    /** 弹幕 / 评论：和播放页共用同一份状态，不另开一套 */
    social: MvSocialUi = MvSocialUi(),
    socialActions: MvSocialActions = MvSocialActions(),
    /** 点左上角头像进 UP 主主页（现在只有 B 站能给 mid；抖音接入后同位置复用） */
    onOpenAuthor: (MvItem) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // 首次进来（列表还空）才拉一次；已经有列表就复用，不然正在看的那条会被刷掉、退回第一条重播
    LaunchedEffect(Unit) {
        if (video.isEmpty()) onLoad()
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
                onOpen = onOpenAt,
                startPosOf = startPosOf,
                onSavePos = onSavePos,
                startPage = startPage,
                onSavePage = onSavePage,
                onLoadMore = onLoadMore,
                onNeedStream = onNeedStream,
                onNeedSocial = onNeedSocial,
                onRetryStream = onRetryStream,
                onStreamBroken = onStreamBroken,
                onFailoverStream = onFailoverStream,
                active = active,
                playerOpen = playerOpen,
                social = social,
                socialActions = socialActions,
                onOpenAuthor = onOpenAuthor,
            )
        }

        // 关键词入口在设置里配，这里只留一条提示：看到的是关键词结果、点一下能回推荐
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
    streamsError: Map<String, com.yanchi.music.ui.Notice>,
    onOpen: (MvItem, Long) -> Unit,
    startPosOf: (String) -> Long,
    onSavePos: (String, Long) -> Unit,
    startPage: Int,
    onSavePage: (Int) -> Unit,
    onLoadMore: () -> Unit,
    onNeedStream: (MvItem) -> Unit,
    onNeedSocial: (MvItem) -> Unit,
    onRetryStream: (MvItem) -> Unit,
    onStreamBroken: (MvItem) -> Unit,
    onFailoverStream: (MvItem) -> Boolean,
    active: Boolean,
    playerOpen: Boolean,
    social: MvSocialUi,
    socialActions: MvSocialActions,
    onOpenAuthor: (MvItem) -> Unit,
) {
    val context = LocalContext.current
    val pagerState = rememberPagerState(initialPage = startPage.coerceIn(0, (video.size - 1).coerceAtLeast(0))) {
        video.size
    }
    // 双击暂停/播放：单击只记一下时间，不动作。
    // 原来单击就暂停，「手一抖想滑、想长按、想调进度」都会被当成暂停 —— 用户体感是「暂停在吞手势」。
    var lastTapAt by remember { mutableLongStateOf(0L) }
    var lastTapId by remember { mutableStateOf<String?>(null) }
    val current = video.getOrNull(pagerState.currentPage)
    val currentStream = current?.let { streams[it.id] }
    var playing by remember { mutableStateOf(false) }
    var brokenTick by remember { mutableIntStateOf(0) }
    var posMs by remember { mutableLongStateOf(0L) }
    var durMs by remember { mutableLongStateOf(0L) }
    // 上一次真正挂到播放器的那条视频 id：换节点（id 不变）和换视频（id 变）靠它区分
    var lastStreamId by remember { mutableStateOf<String?>(null) }
    // 长按 2 倍速时一直挂着的提示，松手就消失
    var speedHint by remember { mutableStateOf(false) }
    // 横向拖动看进度：拖动时显示的落点（毫秒），松手才真 seek
    var scrubMs by remember { mutableStateOf<Long?>(null) }
    var scrubFrom by remember { mutableLongStateOf(0L) }

    var pageW by remember { mutableIntStateOf(1) }
    // 视频流自己的设置面板（0.16.3）
    var feedSettings by remember { mutableStateOf(false) }
    // B0：总线调试面板。启动参数 `--es yanting_panel bus` 时自动打开一次
    var busOpen by remember { mutableStateOf(com.yanchi.music.ui.screens.mv.BusPanelAutoOpen.take()) }
    // 实例所有权在 VideoEngine：feed 和全屏页共用这一个，不再各建一个（0.16.2）
    val player = remember(context) { VideoEngine.instance(context) }

    // 进度条位置：播放中 300ms 刷一次；暂停时也刷，拖完才能立刻对齐
    LaunchedEffect(current?.id, currentStream?.videoUrl) {
        while (true) {
            if (PlaybackHub.playbackState() != Player.STATE_IDLE) {
                posMs = PlaybackHub.position().coerceAtLeast(0L)
                durMs = PlaybackHub.duration().coerceAtLeast(0L)
            }
            kotlinx.coroutines.delay(300)
        }
    }

    // 每秒把当前这条看到哪儿了记下来：切页、进全屏、切别的 tab 回来都能接上
    val curForSave = androidx.compose.runtime.rememberUpdatedState(current)
    LaunchedEffect(current?.id) {
        while (true) {
            current?.let { item ->
                if (PlaybackHub.playbackState() != Player.STATE_IDLE) {
                    onSavePos(item.id, PlaybackHub.position())
                }
            }
            kotlinx.coroutines.delay(1_000)
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        onSavePage(pagerState.currentPage)
    }

    DisposableEffect(Unit) {
        onDispose {
            curForSave.value?.let { onSavePos(it.id, PlaybackHub.position()) }
            onSavePage(pagerState.currentPage)
            // 离开视频页（切到别的 tab、退出这一页）：视频流不做后台播放。
            // 只有 dispose 能保证执行 —— 切 tab 时 VideoScreen 直接从组合树里摘掉，
            // active 变 false 的 LaunchedEffect 也一起没了，暂停只能在这里做。
            if (PlaybackHub.isPlaying() && VideoEngine.ownerOf() == VideoEngine.OWNER_FEED) {
                PlaybackHub.pause()
                FeedLeave.paused = true
                YLog.i("video", "离开视频页 -> 暂停（切 tab / 换页面）")
            }
        }
    }

    // 从别的 tab 切回来时接着放：dispose 里暂停的，回到这一页补上
    LaunchedEffect(Unit) {
        if (!FeedLeave.paused) return@LaunchedEffect
        FeedLeave.paused = false
        if (PlaybackHub.mediaItemCount() > 0 && VideoEngine.ownerOf() == VideoEngine.OWNER_FEED) {
            PlaybackHub.play()
            YLog.i("video", "回到视频页（切 tab 回来）-> 接着放")
        }
    }

    // 视频流不做后台播放：切到别的 App 一律停，回到前台且还在这条才接着放
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val streamNow = rememberUpdatedState(currentStream)
    val currentNow = rememberUpdatedState(current)
    val activeNow = rememberUpdatedState(active)
    // 因为「离开页面/切后台」被顺手停掉的，回来才自动接着放；用户自己按的暂停不算
    var autoPaused by remember { mutableStateOf(false) }

    val startPosNow = rememberUpdatedState(startPosOf)
    // 第一次组合时 active 就是 true，不能当作「回到页面」，否则会拿历史进度去 seek，
    // 表现就是「刚打开、探针读完却从上次位置播」——0.13.99 的现成教训
    var wasActive by remember { mutableStateOf(active) }
    val playerOpenNow = rememberUpdatedState(playerOpen)
    // 这次「不可见」是不是被全屏播放页盖住的；是，才接受它回传的位置
    var coveredByPlayer by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        val justBack = active && !wasActive
        wasActive = active
        if (!active) {
            coveredByPlayer = playerOpenNow.value
            if (PlaybackHub.isPlaying()) {
                PlaybackHub.pause()
                autoPaused = true
                YLog.i("video", "不在视频页上（被播放页/别的页盖住），暂停")
            }
            return@LaunchedEffect
        }
        val fromPlayer = coveredByPlayer
        coveredByPlayer = false
        // 刚在全屏播放页看了一段：那边已经把进度回传了，这里对齐过去再接着放，
        // 否则回来还是从离开时的旧位置开始，进度白记。
        // 只在「真的从不可见变可见、而且是被播放页盖住的」才做，新开视频不参与
        val item = currentNow.value
        val saved = item?.let { startPosNow.value(it.id) } ?: 0L
        if (justBack && fromPlayer && item != null && saved > 0 && PlaybackHub.mediaItemCount() > 0 &&
            kotlin.math.abs(saved - PlaybackHub.position()) > 3_000L
        ) {
            PlaybackHub.seekTo(saved)
            YLog.i("video", "回到视频页，接上播放页回传的位置 ${saved}ms")
        }
        // 从全屏页回来一律把播放器接回当前这条并起播：
        // 只判 owner 不够——实测「owner 还是 feed、但片子已经播完/停在 0」时什么都不做，
        // 表现就是用户说的「退出播放页就不播了」。
        if (justBack && fromPlayer) {
            val cs = streamNow.value
            val it2 = currentNow.value
            if (cs != null && it2 != null) {
                VideoEngine.setSource(
                    context = context,
                    owner = VideoEngine.OWNER_FEED,
                    url = cs.videoUrl,
                    audioUrl = cs.audioUrl,
                    headers = cs.headers,
                    startMs = startPosNow.value(it2.id).coerceAtLeast(0L),
                    repeatOne = true,
                )
                PlaybackHub.play()
                YLog.i(
                    "video",
                    "从全屏回来 -> 接管当前这条 ${it2.id}（owner 原来是 ${VideoEngine.ownerOf()}）",
                )
            }
        }
        if (autoPaused && streamNow.value != null) {
            PlaybackHub.play()
            autoPaused = false
            YLog.i("video", "回到视频页，接着放")
        }
    }
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    if (PlaybackHub.isPlaying()) {
                        PlaybackHub.pause()
                        autoPaused = true
                        YLog.i("video", "切后台，视频流暂停")
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    // 只有「这一页还在前台显示」才恢复；进了播放页/别的 tab 就别出声
                    if (activeNow.value && autoPaused && streamNow.value != null) {
                        PlaybackHub.play()
                        autoPaused = false
                    } else if (!activeNow.value) {
                        YLog.i("video", "回到前台但不在视频页，继续停着")
                    }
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
                YLog.i("video", "isPlaying=$isPlaying state=${PlaybackHub.playbackState()} pos=${PlaybackHub.buffered()}")
            }

            override fun onPlaybackStateChanged(state: Int) {
                YLog.i(
                    "video",
                    "state=" + when (state) {
                        Player.STATE_IDLE -> "IDLE"
                        Player.STATE_BUFFERING -> "BUFFERING"
                        Player.STATE_READY -> "READY"
                        Player.STATE_ENDED -> "ENDED"
                        else -> state.toString()
                    } + " loading=${PlaybackHub.isLoadingNow()} buffered=${PlaybackHub.buffered()}"
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                YLog.w("video", "视频流这屏播不动: ${error.errorCodeName} ${error.message}")
                // 先换节点；备份都试完才标记坏条、自动滑到下一条
                val c = currentNow.value
                if (c == null || !onFailoverStream(c)) brokenTick++
            }
        }
        player.addListener(listener)
        // 中枢在 VideoEngine 建实例时就 attach 过了，这里不再 attach/detach：
        // 谁先销毁就把中枢清空，正是「进全屏后 feed 永远发不出命令」的老病根
        onDispose {
            player.removeListener(listener)
            // 实例不 release：下一个页面还要接着用它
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
        video.getOrNull(from)?.let(onNeedSocial)
    }

    // 兜底：直链到手但 CDN 拉不动时会一直停在 BUFFERING（日志里 buffered=0）。
    // 不再干等固定 4 秒，改成「看它到底有没有在进字节」：
    //   · 1.2 秒内一个字节都没缓冲下来 → 判死节点，立刻换（真死节点 1 秒就能看出来）；
    //   · 有字节在进但慢 → 每进一点就续命，最多给到 8 秒（慢但活的节点不该被误杀）；
    //   · 连续 2.5 秒缓冲量不动（stall）也算死，别让「一直 0」拖到 8 秒。
    LaunchedEffect(current?.id, currentStream?.videoUrl) {
        val cs = currentStream ?: return@LaunchedEffect
        var waited = 0L
        var lastBuf = -1L
        var stallMs = 0L
        var reason = ""
        // 慢节点不该被 1.2 秒判死：PCDN（edge.mountaintoys.cn）起播经常要 2–4 秒才出第一个字节，
        // 线上日志里 1080P 起播后 1.2 秒零字节就切节点，切走的往往正是能用的那一路。
        val vHost = runCatching { java.net.URI(cs.videoUrl).host }.getOrNull().orEmpty()
        val slowNode = vHost.contains("mountaintoys") || vHost.contains("edge.")
        // 探针（Range 2 字节）已经回过 200 的节点，说明它活着、只是起播慢：给它 5 秒。
        // 线上那条 BV1EUCfzoEmC 就是这种——coso1 探测 952ms 通过，1.2 秒没字节就被换掉了。
        val emptyBudget = when {
            cs.pickedByProbe -> 5_000L
            slowNode -> 4_500L
            else -> 3_000L
        }
        while (PlaybackHub.playbackState() != Player.STATE_READY) {
            kotlinx.coroutines.delay(150)
            waited += 150
            val buf = PlaybackHub.buffered()
            if (buf > lastBuf + 100 || buf > lastBuf) {
                stallMs = 0L
            } else {
                stallMs += 150
            }
            lastBuf = buf
            if (buf <= 0L && waited >= emptyBudget) {
                reason = "${emptyBudget / 1000}s 无字节"
                break
            }
            if (stallMs >= 4_000L) {
                reason = "4s 缓冲不涨"
                break
            }
            if (waited >= 10_000L) {
                reason = "10s 上限"
                break
            }
        }
        if (PlaybackHub.playbackState() != Player.STATE_READY) {
            val vHost = runCatching { java.net.URI(cs.videoUrl).host }.getOrNull() ?: "-"
            val aHost = cs.audioUrl?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: "-"
            YLog.w(
                "video",
                "探针判死（$reason，等了 ${waited}ms）: ${current?.id} state=${PlaybackHub.playbackState()} buffered=${PlaybackHub.buffered()} vHost=$vHost aHost=$aHost label=${cs.label}"
            )
            Bus.publish(
                Topic.VIDEO_STREAM,
                VideoStreamPayload(current?.id, "dead", host = vHost, label = cs.label, reason = reason),
                from = "video",
            )
            val c = currentNow.value
            if (c == null) {
                brokenTick++
            } else if (!onFailoverStream(c)) {
                // 备份节点全试完了还没起来：不要直接判这条视频死。
                // 直链是带时效的，重新取一次 playurl 往往就能拿到另一批节点。
                YLog.w("video", "备份都试过，重新取直链再试一次: ${c.id}")
                onRetryStream(c)
            }
        }
    }

    // 运行中卡死监控：上面那段探针只在「进 READY 之前」看；视频播到一半掉进 BUFFERING、
    // 位置不动的情况它管不到，节点就这么一直耗着不切（用户反馈「有些流不自动切节点」就是这个）。
    // 这里每 500ms 对一次账：在播、但 3 秒里播放位置没动、且缓冲只剩不到 1.5 秒 → 换节点。
    LaunchedEffect(current?.id) {
        var lastPos = -1L
        var stuckMs = 0L
        // 只在「这条第一次真的 READY 过」之后才武装：刚 setMediaSource 那几秒本来就在 BUFFERING、
        // buffered=0，那是正常加载，不算卡死（上一版没这一步，新片刚起就被判死、连续换节点）
        var armed = false
        while (true) {
            kotlinx.coroutines.delay(500)
            if (PlaybackHub.playbackState() == Player.STATE_READY) armed = true
            val now = PlaybackHub.position()
            val buf = PlaybackHub.buffered()
            val playing = PlaybackHub.isPlaying() || (PlaybackHub.playbackState() == Player.STATE_BUFFERING)
            if (!armed || !playing) {
                stuckMs = 0L
                lastPos = now
                continue
            }
            if (kotlin.math.abs(now - lastPos) < 150L) {
                stuckMs += 500
            } else {
                stuckMs = 0L
            }
            lastPos = now
            // 播到片尾时位置本来就不动、buffer 也正好贴着尾：那不是卡死，是放完了。
            // 不排掉这段，从全屏回来接上一个「已到最后」的位置就会每 3 秒判一次死、
            // 连切 4 次节点再把这整条丢掉（0.16.2 实测出现过）
            val dur = PlaybackHub.duration()
            val atEnd = dur > 0L && now >= dur - 1_000L || PlaybackHub.playbackState() == Player.STATE_ENDED
            // 「buffer 还落在播放位置后面」= 刚 seek 完正在补数据（state=BUFFERING、pos 钉在目标点上），
            // 这时候位置不动是正常的，不能算卡死。0.16.2 从全屏接回后就是被这个误判连切了 4 次节点。
            val refilling = buf <= now
            val thin = !refilling && buf - now < 1_500L
            val ready = PlaybackHub.playbackState() == Player.STATE_READY
            if (stuckMs >= 3_000L && thin && !atEnd && ready) {
                val c = currentNow.value
                YLog.w("video", "运行中卡死（位置 ${stuckMs}ms 不动，buffered=$buf pos=$now）-> 换节点: ${c?.id}")
                if (c == null || !onFailoverStream(c)) brokenTick++
                stuckMs = 0L
            }
        }
    }

    LaunchedEffect(current?.id, currentStream?.videoUrl, currentStream?.audioUrl) {
        // 不在视频页上（被全屏页盖住）时绝不许碰播放器：合实例以后这里 setSource
        // 就是直接把用户正在全屏看的那条换掉（0.16.2 实测出现过：全屏在播，底下 feed 连换 3 次）
        if (!activeNow.value) {
            YLog.i("video", "不在视频页上，不抢播放器（当前 owner=${VideoEngine.ownerOf()}）")
            return@LaunchedEffect
        }
        if (currentStream == null) {
            PlaybackHub.pause()
        } else {
            // 换节点前后要对一下账：上一个源的总时长，和这一条之前看到哪儿了
            val sameVideo = lastStreamId == current?.id
            val prevDur = if (sameVideo) durMs else 0L
            val prevPos = posMs
            // 只有「同一条视频换节点（URL 变了）」才接着上一处往下放；
            // 新打开一条一律从 0 开始 —— 以前按历史位置续播，探针读完就跳到上次
            // 看到的地方，看着像「没从头播」，这里不再读 startPosOf。
            val restore = if (sameVideo) prevPos else 0L
            // 唯一的 setMediaSource 入口：headers 进快照、循环按 feed 的口径（单条循环）
            VideoEngine.setSource(
                context = context,
                owner = VideoEngine.OWNER_FEED,
                url = currentStream.videoUrl,
                audioUrl = currentStream.audioUrl,
                headers = currentStream.headers,
                startMs = restore,
                repeatOne = true,
            )
            if (restore > 0) {
                YLog.i("video", "同一条换节点，接上位置 ${current?.id} -> ${restore}ms")
            }
            // 换源后自检（只在「同一条视频换了 URL」时才有意义）：
            // 1) seek 目标有没有真的生效；2) 新源总时长和旧源对不对得上。
            // 这两件事以前全靠肉眼在进度条上看，日志里看不出来，所以直接打出来。
            if (prevDur > 0) {
                val ready = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                    while (PlaybackHub.playbackState() != Player.STATE_READY) kotlinx.coroutines.delay(150)
                    true
                } ?: false
                if (!ready) return@LaunchedEffect
                val nowPos = PlaybackHub.position()
                val nowDur = PlaybackHub.duration().coerceAtLeast(0L)
                val wantPos = if (restore > 0) restore else prevPos
                if (wantPos > 1500 && kotlin.math.abs(nowPos - wantPos) > 1500) {
                    YLog.w(
                        "video",
                        "换源后位置对不上: 期望 ${wantPos}ms，实际 ${nowPos}ms -> 再 seek 一次",
                    )
                    PlaybackHub.seekTo(wantPos)
                }
                if (nowDur > 0 && kotlin.math.abs(nowDur - prevDur) > 2_000) {
                    YLog.w(
                        "video",
                        "换源后时长不一致: 上一个 ${prevDur}ms / 这个 ${nowDur}ms（" +
                            "差 ${nowDur - prevDur}ms）label=${currentStream?.label ?: "-"}",
                    )
                }
            }
            val host = runCatching { android.net.Uri.parse(currentStream.videoUrl).host }.getOrNull() ?: "-"
            YLog.i(
                "video",
                "视频流开播 ${current?.id} (${currentStream.label}) host=$host audio=${if (currentStream.audioUrl.isNullOrBlank()) "无" else "有"} url=${currentStream.videoUrl.take(150)}",
            )
            Bus.publish(
                Topic.VIDEO_STREAM,
                VideoStreamPayload(current?.id, "ready", host = host, label = currentStream.label),
                from = "video",
            )
            lastStreamId = current?.id
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // 底部就是一条 22dp 的细进度条，标题和全屏按钮固定让开这点高度，不再跟着控件收缩
        val bottomPad = 26.dp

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
                // 同一个实例只能挂一个 PlayerView 的 surface：全屏页开着时这边必须摘掉，
                // 否则两边抢 surface，回视频流是一帧黑（0.16.2 之前两实例时没这问题，是合实例带出来的）
                view.setPlayer(if (playerOpen) null else player)
                view.visibility = if (currentStream != null) View.VISIBLE else View.INVISIBLE
            },
        )

        // 面板开着时，翻页和画面手势都要让位：以前遮罩是 clickable(onClose)，只吃点击不吃滑动，
        // 从面板外起手一甩就落到 pager 上翻了下一条 —— 评论列表自然一动不动（B1 的真因）
        LaunchedEffect(social.commentsOpen) {
            YLog.i("comments", if (social.commentsOpen) "面板打开：翻页与画面手势让位" else "面板关闭：翻页与画面手势恢复")
        }

        VerticalPager(
            state = pagerState,
            userScrollEnabled = !social.commentsOpen,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
            // 默认 flingBehavior 的 snapPositionalThreshold=0.5：要滑过半屏才认，慢扫基本不切。
            // 真机上「上下滑很难触发下一条」就是这个值太沉。放到 0.18 后，轻扫一小段就翻。
            flingBehavior = PagerDefaults.flingBehavior(
                state = pagerState,
                pagerSnapDistance = PagerSnapDistance.atMost(1),
                snapPositionalThreshold = 0.18f,
            ),
        ) { index ->
            val item = video[index]
            val isCurrent = index == pagerState.currentPage
            val hasStream = streams[item.id] != null
            Box(
                Modifier
                    .fillMaxSize()
                    // 当前屏有画面时本页要透明，才不会把底下的播放器盖住
                    .background(if (isCurrent && hasStream) Color.Transparent else Color.Black)
                    .onSizeChanged { pageW = it.width.coerceAtLeast(1) }
                    // 单击 / 横向拖动放在同一个 pointerInput 里判（拆两个 modifier 时 tap 会先吃掉 down）。
                    // 「点」的判定收紧到「按下与抬起在同一位置」：竖向翻页滑出去就不再触发暂停。
                    // 拖动用和底部进度条同一套相对映射（scrubDeltaMs + 整秒吸附），不是「手指位置=全片时间」。
                    .pointerInput(item.id, item.durationMs, social.commentsOpen) {
                        val slop = viewConfiguration.touchSlop
                        coroutineScope {
                        awaitEachGesture {
                            // 评论面板开着：本页手势整体让位，先等这一轮手指抬起再退，避免抬手被当成单击暂停
                            if (social.commentsOpen) {
                                waitForUpOrCancellation()
                                return@awaitEachGesture
                            }
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // 时长：先信条目带回来的，没有就现问 player（直播流 PlaybackHub.duration() 是 TIME_UNSET）
                            val total = item.durationMs.takeIf { it > 0L }
                                ?: PlaybackHub.duration().takeIf { it > 0L && it != androidx.media3.common.C.TIME_UNSET }
                                ?: 0L
                            val canScrub = isCurrent && hasStream && total > 0L
                            val basePos = if (canScrub) PlaybackHub.position() else 0L
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            var dragged = false
                            var moved = false
                            var dx = 0f
                            // 长按 2 倍速：和全屏页同一套（独立协程计时，不塞进 awaitPointerEvent 循环）。
                            // 阈值 320ms 比 Compose 的 500ms 早一点，手指不会先等得不耐烦。
                            // 取消条件用「2 倍 touchSlop」：真机上完全不动的按住太少，用 slop 会大量被吞。
                            var longFired = false
                            var longCancelled = false
                            // 这一手势里「进过 2 倍速」：松手后不能再被当成一次单击，
                            // 否则表现就是「长按 -> 2x 闪一下 -> 立刻暂停」，用户说「被吞了」就是这个
                            var longDone = false
                            val longSlop = slop * 2f
                            val longJob = launch {
                                delay(320)
                                if (!longCancelled && !dragged &&
                                    PlaybackHub.playbackState() != Player.STATE_IDLE
                                ) {
                                    longFired = true
                                    longDone = true
                                    PlaybackHub.setSpeed(2f)
                                    speedHint = true
                                    YLog.i("video", "长按，2 倍速")
                                }
                            }
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                val dy = ch.position.y - down.position.y
                                dx = ch.position.x - down.position.x
                                if (!moved && (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) moved = true
                                if (!longFired && !longCancelled &&
                                    (kotlin.math.abs(dx) > longSlop || kotlin.math.abs(dy) > longSlop)
                                ) {
                                    longCancelled = true
                                    longJob.cancel()
                                    YLog.i("video", "长按 2 倍速被打断（位移 ${kotlin.math.abs(dx)}/${kotlin.math.abs(dy)}）")
                                }
                                // 已经进 2 倍速：吃掉事件，别让翻页器把这一下手势当成换片
                                if (longFired) ch.consume()
                                if (!ch.pressed) break
                                // 判成纵向为主就立刻退出这个手势循环，把后面所有事件让给翻页：
                                // 以前这里一直读到抬指，虽然没 consume，但和 pager 抢事件判定的时机，
                                // 体感就是「上下滑半天不翻页」。纵向一确认，这里什么都不做了。
                                if (!longFired && kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) >= kotlin.math.abs(dx)) break
                                // 直播流（durationMs<=0）不接相对拖动；横向要明显大于纵向才算 seek，
                                // 阈值从 1.2 倍提到 1.6 倍，斜着滑不会被当成拖动进度而吃掉翻页手势
                                if (canScrub && kotlin.math.abs(dx) > slop * 1.6f &&
                                    kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.6f
                                ) {
                                    dragged = true
                                    scrubMs = com.yanchi.music.ui.components.snapMs(
                                        basePos + com.yanchi.music.ui.components.scrubDeltaMs(dx, w, total),
                                        1000L, total,
                                    )
                                    ch.consume()
                                }
                            }
                            longJob.cancel()
                            if (longFired) {
                                val normal = com.yanchi.music.data.local.VideoPlayPrefs.speed()
                                PlaybackHub.setSpeed(normal)
                                speedHint = false
                                longFired = false
                                YLog.i("video", "松手，回 $normal 倍速")
                            }
                            if (dragged) {
                                scrubMs?.let { target ->
                                    PlaybackHub.seekTo(target)
                                    YLog.i("video", "横向拖动 -> ${target}ms（相对 ${target - basePos}ms）")
                                }
                                scrubMs = null
                            } else if (!moved && !longDone) {
                                if (isCurrent && hasStream) {
                                    val nowMs = android.os.SystemClock.uptimeMillis()
                                    val gap = nowMs - lastTapAt
                                    // 阈值不写死 320：读系统双击超时（一般 300ms），跟系统手感一致
                                    val dtMillis = viewConfiguration.doubleTapTimeoutMillis.toLong()
                                    if (lastTapId == item.id && gap in 0..dtMillis) {
                                        lastTapId = null
                                        lastTapAt = 0L
                                        val wasPlaying = PlaybackHub.isPlaying()
                                        YLog.i(
                                            "video",
                                            "双击画面 -> ${if (wasPlaying) "暂停" else "播放"} " +
                                                "state=${PlaybackHub.playbackState()} pos=${PlaybackHub.position()}",
                                        )
                                        if (wasPlaying) PlaybackHub.pause() else PlaybackHub.play()
                                    } else {
                                        lastTapAt = nowMs
                                        lastTapId = item.id
                                        YLog.i("video", "单击画面（不动作，等第二击；上一击距今 ${gap}ms，窗口 ${dtMillis}ms）")
                                    }
                                } else {
                                    onNeedStream(item)
                                }
                            }
                        }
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
                                text = "这条取不到可播地址：" + err.text + "（" + err.kind.label() + "）",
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
                // 左上角原来是「作者名」小胶囊，现在换成头像 + 名字：头像是有 mid 才能点的入口，
                // 没有 mid（非 B 站来源）就不给点击，不做假入口
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(14.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.55f))
                        // 抖音没有 mid，只有 sec_uid —— 只判 mid 的话抖音这条永远点不动
                        .clickable(enabled = item.authorMid > 0L || item.authorSecUid.isNotBlank()) {
                            onOpenAuthor(item)
                        }
                        .padding(horizontal = 5.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(
                        // 抖音填的是 authorAvatar（avatar_thumb），B 站填 authorFace
                        model = item.authorAvatar ?: item.authorFace,
                        contentDescription = item.author.ifBlank { "UP 主" },
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f)),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = item.author.ifBlank {
                            com.yanchi.music.ui.sourceLabel(item.sourceId)
                        },
                        fontSize = 11.sp,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 150.dp),
                    )
                    if (item.authorMid > 0L || item.authorSecUid.isNotBlank()) {
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                if (item.paid) {
                    PaidBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(14.dp),
                    )
                }
                Column(
                    // 左右留白要「看起来一致」：左边 16dp、右边 74dp（那 74 是给右下的评论胶囊让位），
                    // 以前左边 0、右边 74，标题贴死左边缘，跟下面的细进度条一比就歪
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, end = 74.dp, bottom = bottomPad)
                        .fillMaxWidth(),
                ) {
                    // 长标题：默认两行省略，溢出时给一个「展开」，展开后整条显示、再点「收起」
                    var titleOpen by remember(item.id) { mutableStateOf(false) }
                    var titleOverflow by remember(item.id) { mutableStateOf(false) }
                    Text(
                        text = item.title,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = if (titleOpen) Int.MAX_VALUE else 2,
                        overflow = if (titleOpen) TextOverflow.Clip else TextOverflow.Ellipsis,
                        onTextLayout = { r -> if (!titleOpen) titleOverflow = r.hasVisualOverflow },
                    )
                    if (titleOverflow || titleOpen) {
                        Text(
                            text = if (titleOpen) "收起" else "展开",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .clip(RoundedCornerShape(50))
                                .clickable { titleOpen = !titleOpen }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = com.yanchi.music.ui.sourceLabel(item.sourceId),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.White.copy(alpha = 0.18f))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                        Text(
                            text = (if (item.playCount > 0) formatCount(item.playCount) + " 播放 · " else "") +
                                formatMvDuration(item.durationMs),
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.66f),
                        )
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = bottomPad + 58.dp)
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Palette.Amber)
                        .clickable {
                            val ms = if (isCurrent) PlaybackHub.position() else startPosOf(item.id)
                            onSavePos(item.id, ms)
                            onOpen(item, ms)
                        },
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

        // 弹幕：只画当前这条的；评论面板盖在最上面。
        // 位置由 DanmakuOverlay 自己按帧读，不再跟着 300ms 的进度条时钟一跳一跳。
        com.yanchi.music.ui.screens.mv.DanmakuOverlay(
            cues = if (social.danmakuOn) social.danmaku else emptyList(),
            positionProvider = { PlaybackHub.position() },
            playingProvider = { PlaybackHub.isPlaying() },
            // 全屏页开着时由全屏那一层画：两层同时按帧调度就是日志里双写「轨道数=5 / 7」的来源
            enabled = social.danmakuOn && !playerOpen,
            opacity = social.danmakuOpacity,
            area = social.danmakuArea,
            sizeLevel = social.danmakuSize,
            speedLevel = social.danmakuSpeed,
            emoteRev = social.emoteRev,
            platform = social.platform,
            modifier = Modifier.fillMaxSize().padding(top = 90.dp, bottom = 160.dp),
        )

        // 播放器设置入口：视频流这一栏也能调设置，不用非得进全屏页（0.16.3）
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = bottomPad + 118.dp)
                .size(38.dp)
                .clip(CircleShape)
                .background(Color(0x66000000))
                .clickable { feedSettings = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                androidx.compose.material.icons.Icons.Rounded.Settings,
                contentDescription = "播放设置",
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }

        if (feedSettings) {
            com.yanchi.music.ui.screens.mv.VideoSettingsPanel(
                danmakuOn = social.danmakuOn,
                danmakuOpacity = social.danmakuOpacity,
                danmakuArea = social.danmakuArea,
                danmakuSize = social.danmakuSize,
                danmakuSpeed = social.danmakuSpeed,
                onToggleDanmaku = { socialActions.onToggleDanmaku() },
                onOpacity = { socialActions.onDanmakuOpacity(it) },
                onArea = { socialActions.onDanmakuArea(it) },
                onSize = { socialActions.onDanmakuSize(it) },
                onSpeed = { socialActions.onDanmakuSpeed(it) },
                onClose = { feedSettings = false },
                timerMin = social.timerMin,
                autoNext = social.autoNext,
                repeat = social.repeat,
                pauseAtEnd = social.pauseAtEnd,
                bgAudio = social.bgAudio,
                autoRotate = social.autoRotate,
                onTimer = { socialActions.onTimer(it) },
                onEndAction = { a, b, c -> socialActions.onEndAction(a, b, c) },
                onBgAudio = { socialActions.onBgAudio() },
                onAutoRotate = { socialActions.onAutoRotate(it) },
                onOpenBus = { feedSettings = false; busOpen = true },
                side = false,
            )
        }

        if (busOpen) {
            com.yanchi.music.ui.screens.mv.BusDebugPanel(
                onClose = { busOpen = false },
                side = false,
                bottomSpace = 92.dp,
            )
        }

        // 右侧评论入口：站在最下（抖音竖列的最下就是评论），全屏钮让到它上面一格。
        // 有真实条数就写条数，没有就只留图标
        Row(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = bottomPad + 4.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0x66000000))
                .clickable { socialActions.onOpenComments() }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Forum,
                contentDescription = "评论",
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
            if (social.commentCount > 0) {
                Spacer(Modifier.width(5.dp))
                Text(social.commentCount.toString(), color = Color.White, fontSize = 11.sp)
            }
        }

        // 横向拖动时把落点和总时长摆在画面中间，和底部进度条同一个时间轴
        scrubMs?.let { target ->
            Text(
                text = com.yanchi.music.ui.format.formatPlayTime(target) + "  /  " + formatMvDuration(durMs),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }

        // 长按 2 倍速期间一直挂着，不跟其它控件一起收
        if (speedHint) {
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 56.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("2x", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.Amber)
                Spacer(Modifier.width(6.dp))
                Text("倍速播放中 · 松手回 1x", fontSize = 11.sp, color = Color.White)
            }
        }

        // 底部一条细进度条，抖音那样贴底，不铺黑底也不带按钮行
        ThinSeekBar(
            // 横向拖动时进度条跟着手指动，指纹位置和数字一起变
            positionMs = scrubMs ?: posMs,
            durationMs = durMs,
            onSeek = { target ->
                PlaybackHub.seekTo(target)
                posMs = target
                PlaybackHub.play()
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        )

        if (social.commentsOpen) {
            CommentsPanel(
                comments = social.comments,
                loading = social.commentsLoading,
                error = social.commentsError,
                count = social.commentCount,
                platform = social.platform,
                onClose = { socialActions.onCloseComments() },
                moreLoading = social.commentsMore,
                hasMore = social.commentsHasMore,
                replies = social.replies,
                repliesLoading = social.repliesLoading,
                emoteRev = social.emoteRev,
                onLoadMore = { socialActions.onLoadMoreComments() },
                onLoadReplies = { socialActions.onLoadReplies(it) },
                onCollapseReplies = { socialActions.onCollapseReplies(it) },
                onOpenUser = { socialActions.onOpenUser(it) },
            )
        }
    }
}

/**
 * 视频流「被切走时暂停」的标记。
 *
 * 切 tab 时 VideoScreen 直接从组合树里摘掉，局部状态（autoPaused 那类）跟着没了；
 * 暂停只能在 onDispose 里做，回来时靠这个进程级小标记补一次 play。
 * 只记住「是切走导致停的」一种情况，用户自己按的暂停不算。
 */
internal object FeedLeave {
    @Volatile var paused: Boolean = false
}
