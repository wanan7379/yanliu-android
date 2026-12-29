package com.yanchi.music.ui.screens

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.material.icons.rounded.Send
import com.yanchi.music.data.source.DanmakuSendResult
import com.yanchi.music.data.social.insertEmote
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import com.yanchi.music.player.PlaybackHeaders
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.WebCookieBridge
import com.yanchi.music.core.log.YLog
import com.yanchi.music.ui.theme.Palette
import com.yanchi.music.data.live.LiveHub
import com.yanchi.music.data.live.LiveModes
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.ui.text.EmoteText
import com.yanchi.music.data.source.LivePlay

/**
 * 直播间。
 *
 * **三条路**（0.23.1 起从两条变三条，按「取到什么流」自动选，界面不认具体站）：
 *
 * 1. 原生画面：`LiveHub.play()` 拿到 `hls` + 解码出来是正常尺寸的画面 → media3 `PlayerView`。
 *    B 站、虎牙都走这条，画质档位/全屏由 App 自己控制。
 * 2. **原生声音**：拿到 `hls` 但**没有视频轨**或**画面只有 100 来像素宽**（B 站「聊天室」区的
 *    语音点唱厅、交友房，实测 ts 是 `aac 48k` + `h264 100×178` 的占位图）→ 只出声音，
 *    界面换成封面舞台（大封面 + 主播 + 静音开关），不把那张 100 宽的图糊满屏。
 *    判定见 [LiveModes.voiceOnly]，靠**解码后的真实尺寸**，不靠分区名也不靠 `is_portrait`
 *    （同区 `540×960` 的真竖屏房证明这两个都不成立）。
 * 3. 兜底网页：拿不到、或只给到 `flv`（media3 不吃）→ 回落站方网页。
 *    斗鱼现在走这条：`getH5Play` 要页面自算的 `v`，没接通。
 *
 * 为什么直播另起一个 ExoPlayer 而不是复用主播放器：直播没有进度、没有队列，
 * 混进主播放器会把「正在听的歌」顶掉。这里开独立实例，退出就 release。
 */
@Composable
fun LiveRoomScreen(
    room: LiveRoom,
    onClose: () -> Unit,
    /** 本地关注表里是否已关注 */
    followed: Boolean = false,
    onToggleFollow: () -> Unit = {},
    /** 当前是否在系统画中画小窗：小窗只留画面，不画顶栏 / 弹幕 / 控件 */
    inPip: Boolean = false,
) {
    val ctx = LocalContext.current
    val activity = ctx.findActivity()

    var livePlay by remember(room.id) { mutableStateOf<LivePlay?>(null) }
    /**
     * 要不要挂兜底网页。**必须和 `livePlay == null` 分开**：
     * 那个判断把「还在取流」和「取流结束但没地址」混成了一件，于是轮播房
     * （B 站没有 playurl_info、`LiveHub.play` 回 null）取流结束后既不播也不挂网页，
     * 整片黑 —— 2026-12-30 02:18 日志：`取流 bilibili/10448205 没有可播地址，界面走网页兜底`，
     * 后面一条「直播间网页打开」都没有。
     */
    var webFallback by remember(room.id) { mutableStateOf(false) }
    var qualityKey by remember(room.id) { mutableStateOf("") }
    var loading by remember(room.id) { mutableStateOf(room.liveStatus != LiveRoom.STATUS_OFF) }
    var note by remember(room.id) {
        mutableStateOf(if (room.liveStatus == LiveRoom.STATUS_OFF) "主播未开播，点右上角刷新再查一次" else "正在取流…")
    }
    var liveStatus by remember(room.id) { mutableStateOf(room.liveStatus) }
    var online by remember(room.id) { mutableStateOf(room.online) }
    var reloadTick by remember(room.id) { mutableStateOf(0) }
    var fullscreen by remember { mutableStateOf(false) }
    // 播放器自己报的错（和「取不到地址」分开：一个是没地址，一个是地址播不动）
    var playerErr by remember(room.id) { mutableStateOf<String?>(null) }
    // 断流自动重连次数。直播地址里带 expire（虎牙 hs / tx.hls 族尤其短），房间里播着播着
    // 分片就会 403 —— 表现就是「画面还在，顶上突然一条 ERROR_CODE_IO_BAD_HTTP_STATUS」。
    // 这种错重取一次流（拿到新 expire 的地址）就能好，不该让用户自己去点右上角。
    var autoRelink by remember(room.id) { mutableStateOf(0) }
    // 只有声音。null = 还没判出来（还在取流/未就绪），此时按「有画面」排版，别先给一个假的语音面
    var voice by remember(room.id) { mutableStateOf<Boolean?>(null) }
    var muted by remember(room.id) { mutableStateOf(false) }
    // 自己刚发出去、还没等到 WS 广播回来的弹幕：本地先回显，真假两条到了就替换（见弹幕层）
    val echo = remember(room.id) { mutableStateListOf<LiveDanmaku>() }
    // 控件三层（顶栏 / 右侧 rail / 底栏）统一受这两个开关管：轻点画面显隐，4 秒不动自己收
    var controlsVisible by remember(room.id) { mutableStateOf(true) }
    var lastAction by remember(room.id) { mutableStateOf(System.currentTimeMillis()) }
    var composing by remember(room.id) { mutableStateOf(false) }
    var danmakuOn by remember(room.id) { mutableStateOf(true) }
    var qualitySheet by remember(room.id) { mutableStateOf(false) }

    // 取流：进房一次、切档位一次、点重试一次
    LaunchedEffect(room.id, qualityKey, reloadTick) {
        var status = liveStatus
        if (reloadTick > 0 && status == LiveRoom.STATUS_OFF) {
            // 手动重试时先重新问一次状态：主播可能已经在别处开播了，别永远卡在未开播提示
            val st = runCatching { LiveHub.state(room) }.getOrNull()
            if (st != null) {
                status = st.liveStatus
                liveStatus = st.liveStatus
                if (st.online > 0L) online = st.online
            }
        }
        if (status == LiveRoom.STATUS_OFF) {
            livePlay = null
            webFallback = false
            loading = false
            playerErr = null
            note = "主播未开播，点右上角刷新再查一次"
            return@LaunchedEffect
        }
        loading = true
        webFallback = false
        playerErr = null
        note = "正在取流…"
        val p = runCatching { LiveHub.play(room.sourceId, room.id, qualityKey) }.getOrNull()
        livePlay = p
        // 取流结束了才决定要不要兜底：没地址、或者地址播放器不支持，都交给站方网页
        webFallback = p == null || !p.playable
        loading = false
        note = when {
            // 轮播房（主播下播后循环放录播）站方本来就不给实时流：别写成「这个源没给到直链」，
            // 那句话听起来像源坏了，用户会去内容源里折腾开关
            p == null && status == LiveRoom.STATUS_ROUND ->
                "这个房间在轮播（录播），站方不给实时流，用站方网页播"
            p == null && status == LiveRoom.STATUS_OFF -> "主播未开播，点右上角刷新再查一次"
            p == null -> "这个源没给到直链，用站方网页播"
            !p.playable -> "取到的地址 ${p.format} 播放器不支持，用站方网页播"
            else -> ""
        }
    }

    // 人气是在进房那一刻的快照，播放地址里又不带（B 站 playurl_info 就没有）：
    // 每 60 秒单独问一次房间状态，更新顶部人气与在播态。
    LaunchedEffect(room.id) {
        while (true) {
            delay(60_000)
            val st = runCatching { LiveHub.state(room) }.getOrNull() ?: continue
            if (st.online > 0L) online = st.online
            if (st.liveStatus.isNotBlank()) liveStatus = st.liveStatus
            YLog.i("live", "房间状态刷新 ${room.sourceId}/${room.id} status=${st.liveStatus} online=${st.online}")
        }
    }

    // 重连成功后稳定播 8 秒，才把自动重连计数归零：一重连成功就归零的话，
    // 地址持续失效会变成死循环重取流（每 2 秒一次），比留着红字更糟。
    LaunchedEffect(livePlay) {
        if (livePlay?.playable == true) {
            delay(8_000)
            autoRelink = 0
        }
    }

    val native = livePlay?.playable == true
    // 语音房没有画面可放，全屏和画质都没有意义
    val hasPicture = native && voice != true
    // 自动收控件：正在输入时不收，否则键盘还开着控件先没了
    LaunchedEffect(controlsVisible, lastAction, composing) {
        if (controlsVisible && !composing) {
            delay(4_000)
            controlsVisible = false
        }
    }
    val shownRoom = remember(room, online, liveStatus) {
        room.copy(online = online, liveStatus = liveStatus)
    }
    // 弹幕流只问一次：LiveHub.danmaku() 每次都会打一行日志，放进组合会被反复调用
    val danmakuFeed = remember(shownRoom.sourceId, shownRoom.id) { LiveHub.danmaku(shownRoom) }

    // 有原生画面才允许按 Home 进画中画；网页兜底 / 语音房不进（PiP 抓不到 WebView 画面）
    DisposableEffect(hasPicture) {
        com.yanchi.music.ui.pip.PipEntry.setReady(com.yanchi.music.ui.pip.PipEntry.Kind.Live, hasPicture)
        onDispose { com.yanchi.music.ui.pip.PipEntry.setReady(com.yanchi.music.ui.pip.PipEntry.Kind.Live, false) }
    }
    // 全屏横屏时按 Home 进小窗：先把方向放开，避免小窗仍被锁在横屏
    LaunchedEffect(inPip) {
        if (inPip && fullscreen) {
            fullscreen = false
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // 竖屏退出时把方向还原：这个页面被系统回收时也要还原，否则整机卡在横屏
    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when {
            // 关键：取流还没回来时**不挂 WebView**。
            // 0.23.2 之前这里是 `native -> ... else -> WebFallback(...)`，而 native 要等取流返回
            // 才变 true，于是每次进房都会先起一个站方网页、0.1~1 秒后被原生画面替换。
            // 那个 WebView 里的播放器已经在自动播了（mediaPlaybackRequiresUserGesture=false），
            // 而它又从来没被 destroy —— 退出直播间偶尔还在后台出声，就是这么来的。
            livePlay?.playable == true -> NativePlayer(
                url = livePlay!!.url,
                format = livePlay!!.format,
                headers = livePlay!!.headers,
                room = shownRoom,
                muted = muted,
                inPip = inPip,
                onMuteChange = { muted = it },
                onPlayerError = { msg ->
                    // 播到一半断流（最常见是地址过期 403）：自动重取一次流，静默重连。
                    // 两次还不行才把红字交给用户，让他自己决定要不要出去换房间。
                    if (autoRelink < 2) {
                        autoRelink += 1
                        // 把这次播的地址也打出来：光有错误码看不出是哪个 CDN 族在拒，
                        // 而虎牙 hs/tx/al 三族的限额是分开算的
                        YLog.w(
                            "live",
                            "播放出错，第 $autoRelink 次自动重取流：$msg" +
                                "（原地址 ${livePlay?.line ?: "?"} ${livePlay?.url?.take(60) ?: "-"}）",
                        )
                        playerErr = null
                        reloadTick += 1
                    } else {
                        playerErr = msg
                    }
                },
                onReady = { playerErr = null },
                onTap = {
                    controlsVisible = !controlsVisible
                    lastAction = System.currentTimeMillis()
                },
                onVoiceOnly = { v ->
                    if (voice != v) {
                        voice = v
                        // 判成语音房时把方向也放开：这类房间本来就不该被转成横屏
                        if (v && fullscreen) {
                            fullscreen = false
                            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                    }
                },
            )

            // 兜底网页：只在「取流已经结束、确实没有可播地址」时才挂。
            // 上一版这里是 `livePlay == null -> Unit`，把「还在取流」和「取流失败回 null」
            // 混成一件 —— 轮播房就是这么黑掉的。
            webFallback -> WebFallback(room = shownRoom)

            // 还在取流 / 主播未开播：什么都不挂，别让 WebView 在后台白耗内存
            else -> Unit
        }

        // 直播弹幕：**只在「有原生画面 + 这个源真给了弹幕能力」时叠**。
        // 没有弹幕层的直播间就该是干净画面，所以这里不写「这个源没有弹幕」那种解释文案。
        // 中间层按 room 问，界面不认具体是哪一家站。小窗里不叠弹幕，只留画面。
        // `canSend`：源说能发（B 站）才画底部输入条；画了就一定发得出去，不做点了没反应的摆设。
        val canSend = hasPicture && !inPip && LiveHub.danmakuSendable(shownRoom)
        // 平台表情：按房间拉一次（中间层自己带 10 分钟缓存）。没登录 / 源不支持 / 网络不通都是空表，
        // 这时界面退回 Unicode 码表，输入条和弹幕列表都还能用。
        var emotes by remember(shownRoom.sourceId, shownRoom.id) {
            mutableStateOf<List<com.yanchi.music.data.source.LiveEmoticon>>(emptyList())
        }
        LaunchedEffect(shownRoom.sourceId, shownRoom.id) {
            emotes = LiveHub.emoticons(shownRoom)
        }
        val emoteMap = remember(emotes) { emotes.associateBy { it.code } }
        if (native && !inPip && danmakuOn) {
            LiveDanmakuLayer(
                feed = danmakuFeed, echo = echo,
                bottomInset = if (canSend) 84.dp else 16.dp,
                emotes = emoteMap,
            )
        }
        if (canSend) {
            LiveBottomScrim {
                DanmakuComposer(
                    room = shownRoom,
                    emotes = emotes,
                    onSent = { text ->
                        // 本地先回显一条（user 空 = 只画文本）：等 WS 把这条广播回来时，
                        // 弹幕层会用真实昵称那条替换掉它，见 LiveDanmakuLayer 里的 echo 去重
                        echo.add(LiveDanmaku(text = text))
                        while (echo.size > 3) echo.removeAt(0)
                        lastAction = System.currentTimeMillis()
                    },
                    onFocusChange = { f ->
                        composing = f
                        if (f) {
                            controlsVisible = true
                            lastAction = System.currentTimeMillis()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 加载中：压在画面上的一层，不挡住已出的画面（小窗里也不画）
        if (loading && !inPip) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color(0xFFFF6A1A), strokeWidth = 2.dp)
                    Text("正在取流…", color = Color(0xFFD6D6DA), fontSize = 12.sp,
                        modifier = Modifier.padding(top = 10.dp))
                }
            }
        }

        // 中场卡片：未开播 / 断流。直播会下播、会断，这不是错误弹窗，是常态，所以给「再查一次」
        val offAir = liveStatus == LiveRoom.STATUS_OFF && livePlay?.playable != true
        val broken = !offAir && playerErr != null && livePlay?.playable != true
        if (!inPip && !loading) {
            if (offAir || broken) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (offAir) {
                        LiveOffAirCard(
                            room = shownRoom,
                            onRefresh = {
                                autoRelink = 0
                                reloadTick += 1
                                lastAction = System.currentTimeMillis()
                            },
                        )
                    } else {
                        LiveRetryCard(
                            message = playerErr.orEmpty(),
                            onRetry = {
                                autoRelink = 0
                                playerErr = null
                                reloadTick += 1
                            },
                        )
                    }
                }
            }
        }

        // 控件三层：顶栏（身份与状态）/ 右侧 rail（一次点一下的动作）/ 底栏（说点什么）。
        // 轻点画面显隐，4 秒不动自己收；全屏态用同一套，不再只剩一个退出角标。
        if (!inPip) {
            if (controlsVisible || composing || !hasPicture) {
                LiveTopBar(
                    room = shownRoom,
                    followed = followed,
                    online = online,
                    hint = if (offAir || broken) "" else (playerErr ?: note),
                    onClose = {
                        // 全屏态下「返回」先退全屏：直播平台都是这个语义，
                        // 一不小心把房间退了要重新找回来，代价太大
                        if (fullscreen) {
                            fullscreen = false
                            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        } else {
                            onClose()
                        }
                        lastAction = System.currentTimeMillis()
                    },
                    onToggleFollow = onToggleFollow,
                    onRefresh = {
                        autoRelink = 0
                        reloadTick += 1
                        lastAction = System.currentTimeMillis()
                    },
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                LiveActionRail(
                    danmakuAvailable = native && danmakuFeed != null,
                    danmakuOn = danmakuOn,
                    qualityCount = if (hasPicture) livePlay?.qualities?.size ?: 0 else 0,
                    fullscreen = fullscreen,
                    hasPicture = hasPicture,
                    onToggleDanmaku = {
                        danmakuOn = !danmakuOn
                        lastAction = System.currentTimeMillis()
                    },
                    onQuality = {
                        qualitySheet = true
                        lastAction = System.currentTimeMillis()
                    },
                    onPip = if (hasPicture) {
                        {
                            lastAction = System.currentTimeMillis()
                            // 小窗是 16:9：横屏状态进去会先锁在横屏，这里先放开方向再进
                            activity?.let { a ->
                                com.yanchi.music.ui.pip.PipEntry.enter(
                                    a,
                                    com.yanchi.music.ui.pip.PipEntry.Kind.Live,
                                )
                            }
                        }
                    } else null,
                    onToggleFullscreen = {
                        fullscreen = !fullscreen
                        activity?.requestedOrientation = if (fullscreen) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                        lastAction = System.currentTimeMillis()
                    },
                    modifier = Modifier.align(Alignment.CenterEnd).statusBarsPadding(),
                )
            }
        }

        val play = livePlay
        if (qualitySheet && play != null) {
            LiveQualityDialog(
                play = play,
                current = qualityKey,
                onPick = { k -> if (k != qualityKey) qualityKey = k },
                onDismiss = { qualitySheet = false },
            )
        }
    }
}

/**
 * 直播弹幕层：左下角从下往上滚。
 *
 * 形态选择（不做成「顶上飘过的独立轨道」）：直播弹幕没有时间轴，一条一条按真实到达顺序来，
 * 做成 B 站移动端那种「底部往上顶」的留言区，读起来最省事 —— 也符合念澄说的
 * 「房间 → 弹幕列表 → 界面上从下往上滚」。
 *
 * 只留最近 8 条：再多就把画面盖死了。新的一条进来，最上面那条挤出去，看起来就是往上滚。
 */
@Composable
private fun LiveDanmakuLayer(
    feed: kotlinx.coroutines.flow.Flow<LiveDanmaku>?,
    echo: SnapshotStateList<LiveDanmaku>,
    bottomInset: androidx.compose.ui.unit.Dp = 16.dp,
    emotes: Map<String, com.yanchi.music.data.source.LiveEmoticon> = emptyMap(),
) {
    if (feed == null) return
    val lines = remember(feed) { mutableStateListOf<LiveDanmaku>() }
    LaunchedEffect(feed) {
        lines.clear()
        feed.collect { d ->
            // 自己刚发的那条被 WS 广播回来了：把本地回显的那一条摘掉，用带真实昵称的这条替上。
            // 不这么做就会出现「同一句连着两条」，用户以为发重了。
            val i = echo.indexOfFirst { it.text == d.text }
            if (i >= 0) echo.removeAt(i)
            lines.add(d)
            while (lines.size > 8) lines.removeAt(0)
        }
    }
    // 回显的那几条永远排在最后（它们是最新的），总数仍受 8 条上限约束
    val shown = (lines + echo).takeLast(8)
    if (shown.isEmpty()) return
    Box(
        Modifier.fillMaxSize()
            .padding(start = 12.dp, end = 64.dp, bottom = bottomInset),
        contentAlignment = Alignment.BottomStart,
    ) {
        Column(
            modifier = Modifier.animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            shown.forEach { d ->
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x66000000))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (d.user.isNotBlank()) {
                        Text(
                            d.user, color = Color(0xFFFFB48A), fontSize = 12.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 80.dp),
                        )
                        Text("：", color = Color(0xFFD6D6DA), fontSize = 12.sp)
                    }
                    // 别人的弹幕里 `[大笑]` 这种是**平台表情占位**，不是文字：
                    // 拉到表情表就换成图，没拉到才照原样显示方括号。
                    DanmakuRichText(text = d.text, emotes = emotes)
                }
            }
        }
    }
}

/**
 * 弹幕正文：把 `[大笑]`／`[dog]` 这类平台表情码换成真图，其余照原样。
 *
 * 直接复用评论那套 [EmoteText]：这套 Compose（ui-text 1.8.2）的 `AnnotatedString.Builder`
 * 已没有 `appendInlineContent`（`EmoteText` 文件头有 javap 结论），行内图只能按「文字段/表情段」
 * 切开排。这里只把「码 → 图 URL」的表交给它，别的判断都在它里面。
 */
@Composable
private fun DanmakuRichText(
    text: String,
    emotes: Map<String, com.yanchi.music.data.source.LiveEmoticon>,
) {
    val urls = remember(emotes) {
        emotes.mapValues { it.value.url }
    }
    EmoteText(
        text = text,
        emotes = urls,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = Color.White,
        modifier = Modifier.widthIn(max = 260.dp),
    )
}

/**
 * 直播弹幕输入条。**只在源说 `danmakuSendable` 时才挂**（现在只有 B 站）。
 *
 * 几条取舍：
 * - 表情**分两档**：拉到平台表情（B 站 `GetEmoticons`，按房间）就铺图片表情，整条只发一个时
 *   走 `dm_type=1` + `emoticon_unique`；拉不到（没登录 / 网络不通 / 非 B 站）退回 Unicode 码表，
 *   不至于因为一个附加能力把输入条整个弄坏。
 * - 字数上限**由源给**（[LiveHub.danmakuMaxLen]，B 站 100），按 `codePointCount` 卡，
 *   不是 `length` —— emoji 是代理对，用 `length` 会让「100 个字」变成 50 个 emoji。
 * - 发送中禁用按钮；失败把源翻好的那句人话直接显示在输入条上方，不做「发送失败」这种糊涂话。
 */
@Composable
private fun DanmakuComposer(
    room: LiveRoom,
    /** 平台表情（已按房间拉好）。空表 = 只用 Unicode 码表 */
    emotes: List<com.yanchi.music.data.source.LiveEmoticon> = emptyList(),
    onSent: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** 输入中要告诉页面：别在这时候把控件收掉 */
    onFocusChange: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var tv by remember(room.id) { mutableStateOf(TextFieldValue("")) }
    var sending by remember(room.id) { mutableStateOf(false) }
    var err by remember(room.id) { mutableStateOf<String?>(null) }
    var emojiOpen by remember(room.id) { mutableStateOf(false) }
    val used = tv.text.codePointCount(0, tv.text.length)
    val maxLen = remember(room.id) { LiveHub.danmakuMaxLen(room) }.takeIf { it > 0 } ?: 100

    fun send() {
        if (sending) return
        val text = tv.text.trim()
        if (text.isEmpty()) {
            err = "说点什么再发"
            return
        }
        sending = true
        err = null
        scope.launch {
            val r = runCatching { LiveHub.sendDanmaku(room, text) }.getOrNull()
                ?: DanmakuSendResult.Failed("发送出错")
            sending = false
            when (r) {
                DanmakuSendResult.Ok -> {
                    onSent(text)
                    tv = TextFieldValue("")
                    emojiOpen = false
                    focus.clearFocus()
                }
                is DanmakuSendResult.Failed -> err = r.message
                DanmakuSendResult.Unsupported -> err = "这个源不支持发弹幕"
            }
        }
    }

    Column(
        modifier
            .fillMaxWidth()
            // 键盘 + 系统手势条取「两者中较高的那个」。
            // 以前只有 imePadding()：不弹键盘时它给 0，输入条整个贴在手势条上，
            // 竖屏直播间里最下面那行字正好在小白条位置（真机截图 3/5/7 都是这样）
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xCC101012))
            .padding(8.dp),
    ) {
        if (err != null) {
            Text(err!!, color = Color(0xFFFF9A5A), fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 表情入口以前是一个「🙂」字符：字号一大就像正文里的表情符号，看不出是按钮；
            // 现在用图标 + 打开时点亮，跟旁边输入框是一套控件的样子
            Icon(
                Icons.Rounded.EmojiEmotions,
                contentDescription = if (emojiOpen) "收起表情" else "弹幕表情",
                tint = if (emojiOpen) Palette.Amber else Color(0xFFD6D6DA),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { emojiOpen = !emojiOpen }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .size(22.dp),
            )
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x33FFFFFF))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (tv.text.isEmpty()) {
                    Text("说点什么…", color = Color(0xFF8A8A92), fontSize = 13.sp, maxLines = 1)
                }
                BasicTextField(
                    value = tv,
                    onValueChange = { v ->
                        // 超长直接不接收这一次输入，别让用户先打上去再被截断
                        if (v.text.codePointCount(0, v.text.length) <= maxLen) tv = v
                    },
                    textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                    cursorBrush = SolidColor(Color(0xFFFF6A1A)),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    modifier = Modifier.fillMaxWidth()
                        .onFocusChanged { onFocusChange(it.isFocused) },
                )
            }
            Text(
                "$used/$maxLen",
                color = Color(0xFF8A8A92), fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            IconButton(onClick = { send() }, enabled = !sending, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Rounded.Send, "发送",
                    tint = if (sending) Color(0x55FFFFFF) else Color(0xFFFF6A1A),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (emojiOpen) {
            fun pick(code: String) {
                val r = insertEmote(tv.text, tv.selection.start, tv.selection.end, code, maxLen) ?: return
                val (t, pos) = r
                if (t.codePointCount(0, t.length) <= maxLen) tv = TextFieldValue(t, TextRange(pos))
            }
            if (emotes.isNotEmpty()) {
                // 平台表情：一排 8 个、**全部铺出来并可上下滑**。
                // 以前是 `chunked(8).take(3)` 最多 24 个 —— B 站实测 82 个，等于四分之三的表情
                // 用户永远点不到，还以为「就这么点」。高度限 128dp ≈ 四排，再多就滑。
                Column(
                    Modifier.fillMaxWidth().padding(top = 6.dp)
                        .heightIn(max = 128.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    emotes.chunked(8).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            line.forEach { e ->
                                // 加载/失败都留一个浅底的框：CDN 挂的时候整片空白最容易被当成
                                // 「表情面板坏了」，有框至少能看出这里本来有东西，失败的那格显示个点
                                Box(
                                    Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0x1FFFFFFF))
                                        .clickable { pick(e.code) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    coil3.compose.SubcomposeAsyncImage(
                                        model = e.url,
                                        contentDescription = e.code,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize().padding(2.dp),
                                        loading = {
                                            Box(
                                                Modifier.fillMaxSize()
                                                    .background(Color(0x0FFFFFFF)),
                                            )
                                        },
                                        error = {
                                            Text("·", color = Color(0x66FFFFFF), fontSize = 14.sp)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // 没有平台表情包时退回 Unicode：6 个一行铺两行。
                // 以前 12 个挤一行，小屏上最后两三个会被右边缘切掉（1024dp 以下都见过）
                Column(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for (line in DANMAKU_EMOJI.chunked(6)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            for (e in line) {
                                Text(
                                    e, fontSize = 18.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { pick(e) }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 直播弹幕能用的表情：只有 Unicode 码表，B 站直播没有弹幕表情包接口 */
private val DANMAKU_EMOJI = listOf(
    "😂", "👍", "❤️", "🔥", "😭", "😅", "🤔", "🎉", "😡", "🐶", "🍺", "💤",
)

/**
 * 原生播放。`url` 变了只换流、不重建播放器实例。
 *
 * 同时负责**判「这是不是只有声音」**：拿 `currentTracks` 里有没有视频轨 + `videoSize.width`，
 * 判据抽在 [LiveModes.voiceOnly]，只在 `STATE_READY` 之后判（未就绪时 width 恒 0，会把真视频房误判）。
 */
@Composable
private fun NativePlayer(
    url: String,
    format: String,
    headers: Map<String, String>,
    room: LiveRoom,
    muted: Boolean,
    inPip: Boolean = false,
    onMuteChange: (Boolean) -> Unit,
    onPlayerError: (String) -> Unit,
    /** 播起来了（STATE_READY）要把红字清掉。**必须和 [onPlayerError] 分开**：
     *  以前这里是 `cbErr.value("")`，共用同一个回调，于是每次播放成功都等于上报一次空错误，
     *  外层就会「第 N 次自动重取流」→ 再探测一次虎牙 CDN。播成功→重取→播成功→重取无限打转，
     *  几轮就把 IP 拉到 403 风控、线路全不通、只能走网页兜底黑屏。
     *  真机 20:54 日志里那条「第 1 次自动重取流：（原地址…）」冒号后为空，就是这个空串。 */
    onReady: () -> Unit,
    onVoiceOnly: (Boolean) -> Unit,
    /** 轻点画面：交给页面显隐控件。暂停不再靠点画面，见中间那颗播放键 */
    onTap: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val cbErr = rememberUpdatedState(onPlayerError)
    val cbReady = rememberUpdatedState(onReady)
    val cbVoice = rememberUpdatedState(onVoiceOnly)
    val cbTap = rememberUpdatedState(onTap)
    // 断流后先原地重建一次，不行再重新取流
    var localRetry by remember(url) { mutableStateOf(0) }
    // 用 MutableState 而不是 `by` 委托：listener 里要写它，捕获委托变量会拿到快照值
    val voiceState: MutableState<Boolean> = remember(url) { mutableStateOf(false) }

    // 直播暂停：直播没有进度、不能快进快退，media3 那套默认控件（进度条 / ±5·15 秒 / 上一集下一集 / 倍速）
    // 全是错的语义。这里关掉 useController，点画面自己切 playWhenReady，暂停时中间给一个播放图标。
    val pausedState = remember(url) { mutableStateOf(false) }

    // 播放器要跟取流用同一套头：虎牙 hs/tx.hls.huya.com 与 B 站直播 CDN 都校验 Referer，
    // 裸建的 ExoPlayer 一律 403 —— 界面就是「播放失败 ERROR_CODE_IO_BAD_HTTP_STATUS」。
    val exo = remember(headers) {
        ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(ctx)
                    .setDataSourceFactory(PlaybackHeaders.createHttpFactory(headers, withCookie = true)),
            )
            .build().apply {
            // 直播不带进度，也不能被「上一首/下一首」这类操作影响
            playWhenReady = true
            repeatMode = Player.REPEAT_MODE_OFF
            setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ true)
            setHandleAudioBecomingNoisy(true)
        }
    }

    // 2026-12-30 念澄定的口径（改了这一段的语义）：
    //  - 设置里「直播自动小窗」开着 → 按 Home 变成系统小窗，画面继续；
    //  - 关着 → 不进小窗，但直播**留在后台继续放**（要的是听声音，不是掐掉）。
    // 所以这里不再在 ON_STOP 无条件 pause。0.24.1 加那句是为了修「退出直播间偶尔一直在后台播放」，
    // 而那件事的正确边界是「离开这一页就停」，由下面 `onDispose → exo.release()` 负责；
    // 把「App 进了后台」也当成「离开」，用户明确要后台播放时就会被静音。
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(life, exo) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) {
                YLog.i(
                    "live",
                    "退到后台：画中画开关=" +
                        (if (com.yanchi.music.data.local.PipPrefs.liveAuto()) "开" else "关") +
                        "，继续播（离开房间才停）",
                )
            }
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }

    DisposableEffect(exo) {
        fun judge() {
            if (exo.playbackState != Player.STATE_READY) return
            val hasVideo = exo.currentTracks.groups.any {
                it.type == C.TRACK_TYPE_VIDEO && it.isSupported
            }
            val w = exo.videoSize.width
            val v = LiveModes.voiceOnly(hasVideo, w)
            if (v != voiceState.value) {
                voiceState.value = v
                cbVoice.value(v)
                YLog.i(
                    "live",
                    "画面判定 视频轨=$hasVideo 宽=$w → ${if (v) "只有声音（语音房）" else "正常画面"}",
                )
            }
        }

        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // 把整条 cause 链打出来：只有 errorCodeName 看不出是「HTTP 403」还是「连不上」，
                // 而这两种的修法完全不同（一个是头/身份，一个是网络）
                val chain = generateSequence(error.cause) { it.cause }
                    .take(4)
                    .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
                YLog.w("live", "原生播放出错 ${error.errorCodeName}(${error.errorCode}) $chain")
                // 第一次不惊动外层：重新取流会再向 CDN 打一次探测请求（虎牙同一条 m3u8
                // 被连拉几次就会被判风控 403），先原地用同一个地址重建一次 MediaSource。
                // 地址本身还新鲜时，这一步就能救回来。
                if (localRetry < 1) {
                    localRetry += 1
                    YLog.w("live", "同一地址原地重建一次（本地第 $localRetry 次），先不打 CDN")
                    return
                }
                cbErr.value("播放失败 ${error.errorCodeName}，可点右上角重试")
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    cbReady.value()
                    judge()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) = judge()

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                pausedState.value = !playWhenReady
            }

            override fun onTracksChanged(tracks: Tracks) = judge()
        }
        exo.addListener(listener)
        onDispose {
            exo.removeListener(listener)
            // 先 stop 再 release：release 本身会停，但直播源的 HLS 分片请求还在队列里，
            // 先 stop 能立刻掐断，避免「退出后还有几百毫秒的声音」这种脏尾
            runCatching { exo.stop() }
            exo.release()
        }
    }
    // m3u8 明确按 HLS 处理：默认嗅探对带一堆参数的直播地址不稳
    LaunchedEffect(url, format, localRetry) {
        // m3u8 明确按 HLS 处理：默认嗅探对带一堆参数的直播地址不稳。
        // flv 走 ProgressiveMediaSource + FlvExtractor，mime 用字面量 "video/x-flv"：
        // media3 1.11.1 的 MimeTypes 里没有 FLV 的应用层常量（只有 FlvExtractor.sniff 按
        // 文件头 'FLV' 三字节认），写常量会编译不过。
        val mime = if (format == "flv") "video/x-flv" else MimeTypes.APPLICATION_M3U8
        YLog.i("live", "原生播放装载 $format ${url.take(80)}…")
        exo.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(mime).build())
        exo.prepare()
    }
    LaunchedEffect(muted) { exo.volume = if (muted) 0f else 1f }

    if (voiceState.value) {
        // 语音房：不挂 PlayerView。ExoPlayer 照样出声音（无 surface 时视频解码走占位，音频不受影响），
        // 这样也省掉那张 100×178 图铺满屏的糊。
        VoiceStage(room = room, muted = muted, onMute = onMuteChange)
    } else {
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    PlayerView(c).apply {
                        // 关掉 media3 自带控件：它给的是点播语义（进度条、快进快退、上下集），直播全用不上
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setPlayer(exo)
                        // 轻点画面 = 显隐控件（抖音/B 站直播间的通用语义），暂停交给中间那颗播放键：
                        // 原来点一下画面就暂停，用户想收控件却把直播停了，还得再点一次。
                        setOnClickListener { cbTap.value() }
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                // 卸载时解绑：PlayerView 持有 surface 与 renderer，不放的话 release 之后
                // 它还会拖着一个空 surface 等下一帧
                onRelease = { v -> v.player = null },
                // 小窗里给 media3 自带控件（暂停/继续），大屏里仍用我们自己的播放键：
                // 小窗只有一块巴掌大的画面，自己画按钮既小又抢地方。
                update = { v -> v.setPlayer(exo); v.useController = inPip },
            )
            if (pausedState.value && !inPip) {
                Box(
                    Modifier.align(Alignment.Center).size(64.dp)
                        .background(Color(0x66000000), CircleShape)
                        .clickable {
                            exo.playWhenReady = true
                            YLog.i("live", "点播放键 -> 继续")
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.PlayArrow, "继续播放",
                        tint = Color.White, modifier = Modifier.size(34.dp),
                    )
                }
            }
        }
    }
}

/**
 * 语音房舞台：大封面压暗 + 圆形头像 + 主播名 + 静音开关。
 *
 * 刻意不画频谱/波形：拿不到真实音量数据，画一个假跳动的条就是编造。
 * 底下一行小字说明「画面是站方占位图」，免得用户以为是自己这边没加载出画面。
 */
@Composable
private fun VoiceStage(room: LiveRoom, muted: Boolean, onMute: (Boolean) -> Unit) {
    val cover = room.cover.ifBlank { room.avatar }
    val face = room.avatar.ifBlank { cover }
    Box(Modifier.fillMaxSize()) {
        if (cover.isNotBlank()) {
            AsyncImage(
                model = cover,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(Color(0xB3000000), Color(0xD9000000), Color(0xF5000000)),
                ),
            ),
        )
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (face.isNotBlank()) {
                AsyncImage(
                    model = face,
                    contentDescription = null,
                    modifier = Modifier.size(132.dp).clip(CircleShape)
                        .border(2.dp, Color(0xFFFF6A1A), CircleShape),
                    contentScale = ContentScale.Crop,
                )
            }
            if (room.anchor.isNotBlank()) {
                Text(
                    room.anchor, color = Color.White, fontSize = 18.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            if (room.title.isNotBlank()) {
                Text(
                    room.title, color = Color(0xB3FFFFFF), fontSize = 12.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Text(
                "语音直播 · 只有声音",
                color = Color(0xFFFF6A1A), fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (room.online > 0L) {
                Text(
                    "${compactCount(room.online)} 人气",
                    color = Color(0x80FFFFFF), fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Row(
                Modifier.padding(top = 22.dp)
                    .background(Color(0x33FFFFFF), RoundedCornerShape(999.dp))
                    .clickable { onMute(!muted) }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    if (muted) "已静音" else "正在播放",
                    color = Color.White, fontSize = 12.sp,
                    modifier = Modifier.padding(start = 7.dp),
                )
            }
        }
        Text(
            "画面是站方给的占位图，这个房间本身只有声音",
            color = Color(0x66FFFFFF), fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(start = 24.dp, end = 24.dp, bottom = 84.dp),
        )
    }
}

/** 人气压缩：直播页卡片用的是同一套口径，别在两处写成两个样子 */
internal fun compactCount(n: Long): String = when {
    n >= 100_000_000L -> "${(n / 10_000_000L) / 10.0}亿"
    n >= 10_000L -> "${(n / 1_000L) / 10.0}万"
    n <= 0L -> "—"
    else -> n.toString()
}

/**
 * 站方网页兜底。桌面 UA + 把登录态 Cookie 带过去。
 * 它不负责「播得好」——只保证点进直播间看得见东西，不是空白页或报错框。
 *
 * **这个 WebView 和「常驻签名 WebView」是两个完全不同的实例**（念澄 2026-12-28 特意问过）：
 * 签名那边走 `HiddenShell.makeWeb()` 自己建、`HiddenShell.cleanup()` 自己销毁，
 * 这里就地 `WebView(ctx)` 新建、离开时只销毁这一个。`destroy()` 只作用于本实例，
 * 同进程其它 WebView（签名池里正在跑的那个）不受影响 —— 它们共享的只有 cookie 存储和
 * Chromium 进程，实例生命周期各自独立。**所以这里销毁不会把你常驻的签名 WebView 弄死。**
 * 唯一会互相影响的是 `WebView.pauseTimers()`（那是进程级全局开关），所以这里**刻意不用它**。
 */
@Composable
private fun WebFallback(room: LiveRoom) {
    var status by remember(room.id) { mutableStateOf("正在打开 ${room.anchor} 的直播间…") }
    // 地址问源要，界面不按 sourceId 拼：拼 URL 是站点自己的事（LiveSource.webUrl）
    val url = remember(room.id, room.sourceId) { LiveHub.webUrl(room) }
    if (url.isBlank()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "这个源没有网页地址可回落（${room.sourceId}）",
                color = Color(0xFFD6D6DA), fontSize = 13.sp,
            )
        }
        return
    }

    // 当前这个 WebView 的引用：生命周期暂停、销毁都要它
    var wvRef by remember(room.id) { mutableStateOf<WebView?>(null) }

    // 页面被盖住/App 退后台时把 WebView 的渲染和媒体暂停：
    // 网页里的 <video> 不会因为「看不见了」自己停，这是「退出后还有声音」的另一半来源
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(life, room.id) {
        val obs = LifecycleEventObserver { _, e ->
            val wv = wvRef ?: return@LifecycleEventObserver
            when (e) {
                Lifecycle.Event.ON_PAUSE -> {
                    runCatching { wv.onPause() }
                    YLog.i("live", "直播间网页随页面暂停 ${room.id}")
                }
                Lifecycle.Event.ON_RESUME -> runCatching { wv.onResume() }
                else -> Unit
            }
        }
        life.lifecycle.addObserver(obs)
        onDispose { life.lifecycle.removeObserver(obs) }
    }

    Box(Modifier.fillMaxSize()) {
        // key(room.id)：换一个房间必须重建 WebView 实例。
        // 不加 key 时 AndroidView 会按位置复用上一个实例，新房间的 loadUrl 根本不会执行 ——
        // 连续点进三四个房间时画面停在第一个、声音却可能有两个在响，就是这么来的。
        key(room.id) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                // 离开时必须真的停：WebView 里的 <video> 不会因为「看不见了」自己停。
                // 而且 Android 上 destroy() **不保证**停掉已经起来的 MediaPlayer，
                // 所以顺序是「让页面自己 pause + 摘 src → about:blank → onPause → destroy」，
                // 每一步失败都写日志，不再用无声的 runCatching 吞掉（0.24.0 之前吞了，出问题查不到）。
                onRelease = { wv ->
                    wvRef = null
                    runCatching {
                        wv.evaluateJavascript(
                            "(function(){try{document.querySelectorAll('video,audio').forEach(" +
                                "function(m){try{m.pause();m.muted=true;m.removeAttribute('src');" +
                                "if(m.load)m.load();}catch(e){}});}catch(e){}})()",
                            null,
                        )
                        wv.stopLoading()
                        wv.loadUrl("about:blank")
                        wv.onPause()
                        wv.removeAllViews()
                        wv.destroy()
                        YLog.i("live", "直播间网页已销毁 ${room.id}")
                    }.onFailure { e ->
                        YLog.w("live", "直播间网页销毁失败 ${room.id}：${e.javaClass.simpleName} ${e.message}")
                    }
                },
                factory = { ctx ->
                    @SuppressLint("SetJavaScriptEnabled")
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        settings.loadsImagesAutomatically = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        // 桌面 UA：移动版会拦一层「打开 App」，桌面版直接是播放器
                        settings.userAgentString =
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                            "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                        // 有登录态就带过去：不带只能看低画质，斗鱼连弹幕都发不了。
                        // **按「可注册域」整站推**，不按精确 host：斗鱼的登录 Cookie 落在
                        // `passport.douyu.com`，直播间页在 `www.douyu.com`，只按精确 host 写
                        // 等于一条都没带过去（这就是 L12「网页兜底 Cookie 域传递」）。
                        val pushed = WebCookieBridge.push(cm, CookieStore.allEntries(), url)
                        if (pushed.isEmpty()) {
                            YLog.i("live", "直播间网页无登录态可带 ${android.net.Uri.parse(url).host}")
                        } else {
                            YLog.i(
                                "live",
                                "直播间网页带登录态 ${pushed.size} 条：" +
                                    pushed.map { it.name }.distinct().joinToString(","),
                            )
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) {
                                YLog.i("live", "直播间网页打开 $u")
                            }

                            override fun onPageFinished(view: WebView, u: String?) {
                                status = ""
                                YLog.i("live", "直播间网页加载完成 $u")
                            }

                            override fun onReceivedError(
                                view: WebView, code: Int, desc: String?, failingUrl: String?,
                            ) {
                                status = "网页加载失败 $code $desc"
                                YLog.w("live", "直播间网页失败 $code $desc $failingUrl")
                            }
                        }
                        loadUrl(url)
                        wvRef = this
                    }
                },
            )
        }
        if (status.isNotBlank()) {
            Text(
                status, color = Color(0xFFD6D6DA), fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = 74.dp),
            )
        }
    }
}
