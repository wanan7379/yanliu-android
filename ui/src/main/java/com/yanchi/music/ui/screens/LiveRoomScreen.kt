package com.yanchi.music.ui.screens

import android.content.pm.ActivityInfo
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.live.LiveHub
import com.yanchi.music.data.live.LiveModes
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LivePlay

/**
 * 直播间。
 *
 * **三条路**（按「取到什么流」自动选，界面不认具体站）：
 *
 * 1. 原生画面：`LiveHub.play()` 拿到 `hls` 且解码出来是正常尺寸 → media3 `PlayerView`，
 *    画质档位/全屏由 App 自己控制。
 * 2. **原生声音**：有 `hls` 但没视频轨，或画面只有 100 来像素宽（语音点唱厅，实测 ts 是
 *    `aac 48k` + `h264 100×178` 占位图）→ 只出声音，界面换成封面舞台，不把占位图糊满屏。
 *    判定见 [LiveModes.voiceOnly]，只认**解码后的真实尺寸**，不认分区名也不认 `is_portrait`。
 * 3. 兜底网页：拿不到、或只给到 `flv`（media3 不吃）→ 回落站方网页。
 *
 * 直播另起一个 ExoPlayer，不复用主播放器：直播没有进度、没有队列，
 * 混进去会把「正在听的歌」顶掉。独立实例，退出就 release。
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
     * 要不要挂兜底网页。**必须和 `livePlay == null` 分开**：那个判断把「还在取流」
     * 和「取流结束但没地址」混成一件，轮播房（站方不给 playurl_info、`LiveHub.play` 回 null）
     * 取流结束后既不播也不挂网页，整片黑。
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
    // 断流自动重连次数。直播地址里带 expire（虎牙 hs / tx.hls 族尤其短），播着播着分片就 403
    // （顶上一条 ERROR_CODE_IO_BAD_HTTP_STATUS）。重取一次流拿到新 expire 就能好，不用用户去点刷新。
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
            // 轮播房（主播下播后循环放录播）站方本来就不给实时流：别写成「源没给到直链」，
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

    // 小窗状态：与设置页同一个开关，页内这颗按钮只翻状态，不负责「现在立刻进小窗」。
    // 关着时按 Home 不进小窗，但直播继续后台出声、实例不销毁（离开房间才 release）。
    var pipOn by remember { mutableStateOf(com.yanchi.music.data.local.PipPrefs.liveAuto()) }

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
            // 关键：取流还没回来时**不挂 WebView**。按 `native -> ... else -> WebFallback` 写，
            // 每次进房都会先起一个站方网页、0.1~1 秒后被原生画面替换，而那个 WebView 里的播放器
            // 已经在自动播（mediaPlaybackRequiresUserGesture=false）又从不 destroy，退出后还在后台出声。
            livePlay?.playable == true -> NativePlayer(
                url = livePlay!!.url,
                format = livePlay!!.format,
                headers = livePlay!!.headers,
                room = shownRoom,
                muted = muted,
                inPip = inPip,
                onMuteChange = { muted = it },
                onPlayerError = { msg ->
                    // 播到一半断流（最常见是地址过期 403）：自动重取一次流，两次不行才把红字交给用户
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

            // 兜底网页：只在「取流已经结束、确实没有可播地址」时才挂，
            // 不能写成 `livePlay == null -> Unit`，那会把「还在取流」和「取流失败回 null」混成一件。
            webFallback -> WebFallback(room = shownRoom)

            // 还在取流 / 主播未开播：什么都不挂，别让 WebView 在后台白耗内存
            else -> Unit
        }

        // 直播弹幕：**只在「有原生画面 + 这个源真给了弹幕能力」时叠**，没有弹幕层就是干净画面，
        // 所以不写「这个源没有弹幕」那种解释文案。小窗里不叠弹幕，只留画面。
        // `canSend`：源说能发才画底部输入条，画了就一定发得出去，不做点了没反应的摆设。
        val canSend = hasPicture && !inPip && LiveHub.danmakuSendable(shownRoom)
        // 平台表情：按房间拉一次（中间层自带 10 分钟缓存）。没登录 / 源不支持 / 网络不通都是空表，
        // 这时界面退回 Unicode 码表，输入条和弹幕列表都还能用。
        var emotes by remember(shownRoom.sourceId, shownRoom.id) {
            mutableStateOf<List<com.yanchi.music.data.model.LiveEmoticon>>(emptyList())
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
                    // 横屏顶栏压薄（刷新已挪到右侧竖排）
                    compact = fullscreen,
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
                    pipOn = pipOn,
                    onTogglePip = if (hasPicture) {
                        {
                            lastAction = System.currentTimeMillis()
                            pipOn = !pipOn
                            com.yanchi.music.data.local.PipPrefs.setLiveAuto(pipOn)
                            YLog.i("live", "小窗状态 -> ${if (pipOn) "开" else "关"}（按 Home 才进小窗）")
                            android.widget.Toast.makeText(
                                ctx,
                                if (pipOn) "小窗已开 · 切到别的应用会缩成小窗" else "小窗已关 · 切应用只在后台出声",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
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
                    // 横屏顶栏不放刷新，改到竖排最下：全屏时顶栏要薄，而断流是常态
                    onRefresh = if (fullscreen) {
                        {
                            autoRelink = 0
                            reloadTick += 1
                            lastAction = System.currentTimeMillis()
                        }
                    } else null,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .statusBarsPadding()
                        // 竖排贴右下（B 站 / 抖音同位置）；底部有弹幕输入条时整个让开，
                        // 否则「全屏」那颗会压在输入框右上角
                        .padding(bottom = if (canSend) 84.dp else 18.dp),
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
/** 人气压缩：直播页卡片用的是同一套口径，别在两处写成两个样子 */
internal fun compactCount(n: Long): String = when {
    n >= 100_000_000L -> "${(n / 10_000_000L) / 10.0}亿"
    n >= 10_000L -> "${(n / 1_000L) / 10.0}万"
    n <= 0L -> "—"
    else -> n.toString()
}
