package com.yanchi.music.ui.screens


import android.content.Context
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.bridge.WebViewInfo
import com.yanchi.music.data.source.douyin.DouyinWeb
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.webview.DouyinHook
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.libSourceNames
import com.yanchi.music.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * 设置页。我的页只留歌单与历史，音源/本地/缓存/日志/清历史/关于/外观都收到这里。
 * 全部是真实入口，不含占位项。
 */
@Composable
fun SettingsScreen(
    darkTheme: Boolean,
    onToggleTheme: (Boolean) -> Unit,
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenLocal: () -> Unit,
    onOpenCache: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenDouyinVerify: () -> Unit = {},
    /** 设置里保存视频流关键词，正在看视频栏的话立刻按新词重拉 */
    onClearHistory: () -> Unit,
    onClearHistoryDone: () -> Unit = {},
    /** 视频播放：从播放页的「播放设置」面板搬过来的那几项 */
    videoBgAudio: Boolean = true,
    videoAutoNext: Boolean = false,
    videoPauseAtEnd: Boolean = false,
    videoAutoRotate: Boolean = true,
    videoTimerMin: Int = 0,
    onVideoBgAudio: () -> Unit = {},
    onVideoEndAction: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> },
    onVideoAutoRotate: (Boolean) -> Unit = {},
    onVideoTimer: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val versionName = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull() ?: "-"
    }
    // 这两项直接读写本地偏好：播放页每次进都重读，所以设置页改完立刻生效（B14）
    var vScale by remember { mutableStateOf(com.yanchi.music.data.local.VideoViewPrefs.scale()) }
    var vSpeed by remember { mutableStateOf(com.yanchi.music.data.local.VideoPlayPrefs.speed()) }
    var vRemember by remember { mutableStateOf(com.yanchi.music.data.local.VideoPlayPrefs.rememberQuality()) }
    val vQLabel = remember { com.yanchi.music.data.local.VideoPlayPrefs.qualityLabel() }
    var confirmClear by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    val sourceCount = remember { SourceRegistry.online().size }

    // 网络节奏：进页面读一次当前值，滑动即写盘并立即推给两个闸
    var gateConcurrency by remember { mutableStateOf(com.yanchi.music.core.network.GatePrefs.concurrency()) }
    var gateInterval by remember { mutableStateOf(com.yanchi.music.core.network.GatePrefs.intervalMs()) }
    var gateSlow by remember { mutableStateOf(com.yanchi.music.core.network.GatePrefs.slowIntervalMs()) }

    // 抖音现签脚本：在这里改、在这里跑，改完立刻就是 App 用的那一份，不用重打包
    var hookOpen by remember { mutableStateOf(false) }
    // 关键词编辑：null = 没开着，否则是 "video" / "music"
    var hookText by remember { mutableStateOf("") }
    var hookResult by remember { mutableStateOf<String?>(null) }
    var hookRunning by remember { mutableStateOf(false) }
    var hookMobileUa by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // 用 Column 而不是 Box：固定标题条 + 下面可滚内容各自占位，
    // 滚动内容不会盖到标题上，也不会从状态栏底下穿出来
    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 标题条固定在顶上；下面内容太长自己滚，别把「设置 + 返回」滚出屏幕
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "设置",
                fontSize = 26.sp,
                fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 10.dp)
                .padding(bottom = 24.dp),
        ) {
            Spacer(Modifier.height(6.dp))

            // 内容源：设置页里唯一的亮橙卡，点进去是内容源
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFFFF7A22), Color(0xFFE8580C))))
                    .clickable(onClick = onOpenSources)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "内容源",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1A0D00),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "$sourceCount 个源实时解析 · 登录、开关、本机实测都在这里",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = Color(0xFF1A0D00).copy(alpha = 0.70f),
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = Color(0xFF1A0D00),
                    modifier = Modifier.size(20.dp),
                )
            }

            Spacer(Modifier.height(12.dp))

            // 外观
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "外观",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (darkTheme) "深色 · 暗黑 + 橙" else "浅色 · 暖白 + 橙",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = darkTheme,
                    onCheckedChange = onToggleTheme,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Palette.Amber,
                        uncheckedThumbColor = Color(0xFF8A8A92),
                        uncheckedTrackColor = Color(0xFFD8D5CE),
                        uncheckedBorderColor = Color.Transparent,
                    ),
                )
            }

            Spacer(Modifier.height(12.dp))

            // 网络节奏：全局并发 + 同域请求间隔。改完立刻生效，不用重出包；
            // 站点风控收紧（B 站 412、荔枝 403）时往回收，网络好时放开
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(vertical = 4.dp),
            ) {
                Text(
                    text = "网络节奏",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 2.dp),
                )
                GateSlider(
                    title = "全局并发",
                    value = gateConcurrency.toFloat(),
                    valueText = "$gateConcurrency 路",
                    desc = "同时在飞的请求数上限；开大搜索更快，被风控就收回",
                    range = com.yanchi.music.core.network.GatePrefs.MIN_CONCURRENCY.toFloat()..
                        com.yanchi.music.core.network.GatePrefs.MAX_CONCURRENCY.toFloat(),
                    steps = 0,
                    onChange = { v ->
                        gateConcurrency = v.toInt()
                        com.yanchi.music.core.network.GatePrefs.putConcurrency(gateConcurrency)
                    },
                )
                GateSlider(
                    title = "同域间隔",
                    value = gateInterval.toFloat(),
                    valueText = "$gateInterval ms",
                    desc = "同一域名两次请求的最小间隔，越小越快（下限 30ms）",
                    range = com.yanchi.music.core.network.GatePrefs.MIN_INTERVAL_MS.toFloat()..
                        com.yanchi.music.core.network.GatePrefs.MAX_INTERVAL_MS.toFloat(),
                    steps = 0,
                    onChange = { v ->
                        gateInterval = v.toInt()
                        com.yanchi.music.core.network.GatePrefs.putIntervalMs(gateInterval)
                    },
                )
                GateSlider(
                    title = "B 站间隔",
                    value = gateSlow.toFloat(),
                    valueText = "$gateSlow ms",
                    desc = "B 站 web 接口单独放慢，412 频繁就加大",
                    range = com.yanchi.music.core.network.GatePrefs.MIN_SLOW_INTERVAL_MS.toFloat()..
                        com.yanchi.music.core.network.GatePrefs.MAX_SLOW_INTERVAL_MS.toFloat(),
                    steps = 0,
                    onChange = { v ->
                        gateSlow = v.toInt()
                        com.yanchi.music.core.network.GatePrefs.putSlowIntervalMs(gateSlow)
                    },
                )
            }

            Spacer(Modifier.height(12.dp))

            // 视频播放：定时关闭 / 连播 / 后台 / 自动旋转
            // 这些不需要对着画面调，放播放页只会把「弹幕设置」挤得看不见；弹幕本身仍留在播放页。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(vertical = 4.dp),
            ) {
                Text(
                    text = "视频播放",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 2.dp),
                )
                VideoSwitchRow(
                    title = "后台音频",
                    desc = "切后台或熄屏后继续出声",
                    checked = videoBgAudio,
                    onChange = { onVideoBgAudio() },
                )
                VideoSwitchRow(
                    title = "自动连播",
                    desc = "一条放完自动接下一条",
                    checked = videoAutoNext,
                    onChange = { if (it) onVideoEndAction(true, false, false) else onVideoEndAction(false, false, false) },
                )
                VideoSwitchRow(
                    title = "播完暂停",
                    desc = "放完停在最后一帧，不自动跳",
                    checked = videoPauseAtEnd,
                    onChange = { if (it) onVideoEndAction(false, false, true) else onVideoEndAction(false, false, false) },
                )
                VideoSwitchRow(
                    title = "自动旋转",
                    desc = "横屏时跟随重力方向",
                    checked = videoAutoRotate,
                    onChange = onVideoAutoRotate,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "定时关闭",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    listOf("关" to 0, "15" to 15, "30" to 30, "60" to 60).forEach { (label, v) ->
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            color = if (videoTimerMin == v) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (videoTimerMin == v) Palette.Amber else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { onVideoTimer(v) }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                // 画面缩放：默认档决定每条视频进播放页时怎么填屏。
                // 以前这档只在播放页临时点，退出就靠「上次记住的」猜，设置里根本没有入口。
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "画面缩放",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    com.yanchi.music.data.model.VideoScale.entries.forEach { v ->
                        val on = vScale == v
                        Text(
                            text = v.label,
                            fontSize = 11.sp,
                            color = if (on) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (on) Palette.Amber else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable {
                                    vScale = v
                                    com.yanchi.music.data.local.VideoViewPrefs.setScale(v)
                                    YLog.i("settings", "画面缩放 -> ${v.label}")
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                // 默认倍速：进播放页就是这一档，不用每条视频重选
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "默认倍速",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    listOf(1f, 1.25f, 1.5f, 2f).forEach { v ->
                        val on = kotlin.math.abs(vSpeed - v) < 0.01f
                        Text(
                            text = if (v == 1f) "1x" else "${v}x",
                            fontSize = 11.sp,
                            color = if (on) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (on) Palette.Amber else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable {
                                    vSpeed = v
                                    com.yanchi.music.data.local.VideoPlayPrefs.setSpeed(v)
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                // 记住上次选的画质档
                VideoSwitchRow(
                    title = "记住上次画质",
                    desc = if (vRemember) {
                        vQLabel?.let { "进播放页直接切到「$it」" } ?: "还没选过，从源给的最高档开始"
                    } else "每次都从源给的最高档开始",
                    checked = vRemember,
                    onChange = {
                        vRemember = it
                        com.yanchi.music.data.local.VideoPlayPrefs.setRememberQuality(it)
                    },
                )
            }

            Spacer(Modifier.height(12.dp))

            // 本地文件与缓存
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                SettingRow(Icons.Rounded.LibraryMusic, "本地音乐", onOpenLocal)
                SettingDivider()
                SettingRow(Icons.Rounded.CleaningServices, "缓存管理", onOpenCache)
            }

            Spacer(Modifier.height(12.dp))


            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                // 抖音验证窗 / 现签脚本这两个入口先收起：feed 已经能自己拉，
                // 留着只会让人以为还要手动滑一次
                SettingRow(Icons.Rounded.Article, "运行日志", onOpenLogs)
                SettingDivider()
                SettingRow(Icons.Rounded.DeleteSweep, "清空播放历史") { confirmClear = true }
                SettingDivider()
                SettingRow(Icons.Rounded.Info, "关于砚流") { showAbout = true }
            }

            Spacer(Modifier.height(20.dp))

            Text(
                text = "砚流 ${versionName.substringBefore('-')}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.42f),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "曲库来自" + libSourceNames() +
                    " $sourceCount 个源，直链实时解析，拿不到就换源找同款。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.42f),
            )
        }
    }

    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            title = { Text("砚流") },
            text = {
                val ctx = LocalContext.current
                val kern = remember { WebViewInfo.current(ctx) }
                val kernOld = kern.major in 1 until WebViewInfo.MIN_MAJOR
                val kernTip = if (kernOld) {
                    "\n（低于 ${WebViewInfo.MIN_MAJOR}，抖音现签会直接跳过，网页也可能显示异常。点下面「去更新内核」）"
                } else ""
                Text(
                    "版本 $versionName\n" +
                        "曲库来自 $sourceCount 个已接入源，直链实时解析，拿不到就换源找同款。\n" +
                        "源清单对齐开源项目 musicdl 2.14.2（57 个），没接上的在内容源能看见，不是悄悄吞掉。\n\n" +
                        "网页内核：${kern.pkg}\n${kern.version}$kernTip",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
            },
            dismissButton = {
                TextButton(onClick = {
                    val pkg = WebViewInfo.current(context).pkg
                    val intent = if (pkg.contains(".")) {
                        android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:$pkg"),
                        )
                    } else {
                        android.content.Intent(android.provider.Settings.ACTION_APPLICATION_SETTINGS)
                    }
                    runCatching { context.startActivity(intent) }
                    showAbout = false
                }) { Text("去更新内核") }
            },
            confirmButton = { TextButton(onClick = { showAbout = false }) { Text("知道了") } },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空播放历史？") },
            text = { Text("只清掉本机的播放记录，不影响搜索和收藏。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearHistory()
                    onClearHistoryDone()
                }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
    if (hookOpen) {
        Dialog(onDismissRequest = { if (!hookRunning) hookOpen = false }) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 660.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "抖音现签脚本",
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Black,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = if (DouyinHook.isCustom(context)) "你改过的版" else "出厂版",
                            fontSize = 10.sp,
                            color = Palette.Amber,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Palette.Amber.copy(alpha = 0.14f))
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "改完点「运行」：会在后台开一个隐藏 WebView 打开抖音首页跑这份脚本，" +
                            "抓到的组数和首组前三条标题会直接报在下面，同时写进运行日志。改过的脚本会一直生效，不用重装 App。",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = hookText,
                        onValueChange = { if (it.length < 8000) hookText = it },
                        modifier = Modifier.fillMaxWidth().height(260.dp),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        ),
                        shape = RoundedCornerShape(14.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "用手机 UA 打开（桌面 UA 配 Android WebView 指纹容易被判异常、弹验证码）",
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = hookMobileUa,
                            onCheckedChange = {
                                hookMobileUa = it
                                DouyinHook.setMobileUa(context, it)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = Palette.Amber,
                                uncheckedThumbColor = Color(0xFF8A8A92),
                                uncheckedTrackColor = Color(0xFF3A3A3E),
                                uncheckedBorderColor = Color.Transparent,
                            ),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    hookResult?.let { txt ->
                        SelectionContainer {
                            Text(
                                text = txt,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = if (txt.startsWith("注入") && !txt.contains("没截到")) Palette.Amber
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                    as? android.content.ClipboardManager
                                if (cm != null) {
                                    cm.setPrimaryClip(
                                        android.content.ClipData.newPlainText("砚流现签结果", txt)
                                    )
                                    android.widget.Toast.makeText(context, "结果已复制", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }) { Text("复制结果", fontSize = 11.sp, color = Palette.Amber) }
                        }
                        Spacer(Modifier.height(2.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                hookText = DouyinHook.DEFAULT
                                hookResult = "已恢复出厂脚本（还没跑）"
                            },
                            enabled = !hookRunning,
                        ) { Text("恢复出厂", fontSize = 12.sp) }
                        Spacer(Modifier.weight(1f))
                        if (hookRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Palette.Amber,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        TextButton(
                            onClick = {
                                if (hookRunning || hookText.isBlank()) return@TextButton
                                DouyinHook.save(context, hookText)
                                hookRunning = true
                                hookResult = "正在打开抖音首页跑脚本…（最多 40 秒）"
                                scope.launch {
                                    val r = if (HiddenShell.isReady()) {
                                        runCatching { DouyinWeb.probe(hookText, mobileUa = hookMobileUa) }
                                            .getOrElse { e ->
                                                YLog.w("hook", "手跑失败 ${e.message}")
                                                "跑失败：${e.message ?: e::class.simpleName}"
                                            }
                                    } else {
                                        "隐藏 WebView 还没挂上（App 刚启动就点进来了？等一下再试）"
                                    }
                                    hookResult = r
                                    hookRunning = false
                                }
                            },
                            enabled = !hookRunning,
                        ) { Text("运行", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Palette.Amber) }
                        TextButton(
                            onClick = { if (!hookRunning) hookOpen = false },
                            enabled = !hookRunning,
                        ) { Text("关闭", fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
        modifier = Modifier.size(20.dp),
    )
    Spacer(Modifier.width(14.dp))
}

@Composable
private fun SettingRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon)
        Text(
            text = label,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SettingDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 50.dp)
            .height(1.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
    )
}


/** 设置页里的开关行：标题 + 一行说明 + 开关 */
@Composable
private fun VideoSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(desc, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Palette.Amber,
                uncheckedThumbColor = Color(0xFF8A8A92),
                uncheckedTrackColor = Color(0xFFD8D5CE),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/**
 * 网络节奏的一根滑杆：标题 + 当前值 + 一行实话说明，下面才是滑杆本体。
 * 拖完立刻落盘（[onChange] 里就是 putXxx + apply），不设「保存」按钮——
 * 这几个数就是要边试边看效果，多点一步反而碍事。
 */
@Composable
private fun GateSlider(
    title: String,
    value: Float,
    valueText: String,
    desc: String,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Palette.Amber)
        }
        Text(desc, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = Palette.Amber,
                activeTrackColor = Palette.Amber,
                inactiveTrackColor = Color(0xFFD8D5CE),
            ),
        )
    }
}
