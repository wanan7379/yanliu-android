package com.yanchi.music.ui.screens.mv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.SentimentSatisfied
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.yanchi.music.data.model.DanmakuCue
import com.yanchi.music.data.social.insertEmote
import com.yanchi.music.data.model.VideoComment
import com.yanchi.music.ui.text.EmotePicker
import com.yanchi.music.ui.text.EmoteText
import com.yanchi.music.ui.theme.Palette

/**
 * 弹幕里的一小段：文字、本地表情码、或图片弹幕的网络地址。
 *
 * 第三种的来源是数据层：B 站的表情弹幕现在走 `action = picture:<url>`（见 `DanmakuProto`），
 * 整条就是一个固定图片，不需要再按码表切。
 */
private class DmPart(val text: String?, val code: String?, val raw: String?, val url: String? = null) {
    companion object {
        fun txt(t: String) = DmPart(t, null, null)
        fun img(code: String) = DmPart(null, code, code)
        fun net(url: String) = DmPart(null, null, url, url)
    }
}

/**
 * 把一条弹幕按「表里认识的表情码」切开。
 *
 * 表里没有这个码就不切 —— 原样显示 `[某某]` 比画错图好；一条里一个都没有时返回空，
 * 调用方就继续走「整条文字一次 measure」的老路径，不给绝大多数弹幕加开销。
 */
private fun splitDanmaku(raw: String, table: Map<String, String>): List<DmPart> {
    if (table.isEmpty() || raw.isEmpty()) return emptyList()
    var has = false
    var i = 0
    while (i < raw.length) {
        if (raw[i] == '[') {
            val j = raw.indexOf(']', i + 1)
            if (j > i + 1 && table.containsKey(raw.substring(i, j + 1))) { has = true; break }
        }
        i++
    }
    if (!has) return emptyList()
    val out = ArrayList<DmPart>(4)
    val sb = StringBuilder()
    i = 0
    while (i < raw.length) {
        val c = raw[i]
        if (c == '[') {
            val j = raw.indexOf(']', i + 1)
            if (j > i + 1) {
                val code = raw.substring(i, j + 1)
                if (table.containsKey(code)) {
                    if (sb.isNotEmpty()) { out.add(DmPart.txt(sb.toString())); sb.setLength(0) }
                    out.add(DmPart.img(code))
                    i = j + 1
                    continue
                }
            }
        }
        sb.append(c)
        i++
    }
    if (sb.isNotEmpty()) out.add(DmPart.txt(sb.toString()))
    return out
}

/**
 * 弹幕层。
 *
 * 位置 = 「当前播放位置 - 这条弹幕出现的时间」；每条从右边缘往左走一遍，
 * 走完约 9 秒（速度档会缩放这个时长）就不再画。行数按「显示区域」算：
 * 区域占屏幕多少高度就分多少条轨道，1/4 屏大概 5 条，不会把画面糊死。
 *
 * 文字测量按（弹幕列表 + 字号）缓存，每帧只算 x/y，不重新排版。
 */
@Composable
fun DanmakuLayer(
    cues: List<DanmakuCue>,
    positionMs: Long,
    enabled: Boolean,
    opacity: Float,
    area: Float,
    sizeLevel: Int,
    speedLevel: Int,
    /** 表情表版本号（`UiState.emoteRev`）：表或本地图变了就重切段、重读图 */
    emoteRev: Int = 0,
    /** 来源平台：B 站与抖音的码表不通（`[doge]` 在两边不是同一张图），按它各自取表 */
    platform: String = "bilibili",
    modifier: Modifier = Modifier,
) {
    if (!enabled || cues.isEmpty()) return
    // 弹幕里的 `[笑哭]` 这类码：只有「本地已经落盘的图」才画，没图就原样显示文字，
    // 不在弹幕层请求网络（每帧几十条，一请求就卡）
    val ctx = LocalContext.current
    val emoteTable = remember(emoteRev, platform) {
        // 走注册表：platform 是数据自带的字段，界面不认识它后面是哪个实现
        com.yanchi.music.data.source.SourceRegistry.emote(platform).localSnapshot()
    }
    // 只给「含已知表情码」的弹幕切段，其余仍走「整条文字一次 measure」的老路径
    val dmParts = remember(cues, emoteTable) {
        val anyNet = cues.any { it.imageUrl != null }
        if (emoteTable.isEmpty() && !anyNet) null
        else Array(cues.size) { i ->
            val url = cues[i].imageUrl
            if (url != null) listOf(DmPart.net(url))
            else splitDanmaku(cues[i].text, emoteTable).ifEmpty { null }
        }
    }
    val emoteImgs = remember(emoteTable) { HashMap<String, ImageBitmap>() }
    LaunchedEffect(dmParts, emoteTable) {
        if (emoteTable.isEmpty() || dmParts == null) return@LaunchedEffect
        val need = HashSet<String>()
        for (parts in dmParts) parts?.forEach { p -> p.code?.let { need.add(it) } }
        if (need.isEmpty()) return@LaunchedEffect
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val out = HashMap<String, ImageBitmap>(need.size)
            for (code in need) {
                val path = emoteTable[code] ?: continue
                val bmp = runCatching { android.graphics.BitmapFactory.decodeFile(path) }.getOrNull() ?: continue
                out[code] = bmp.asImageBitmap()
            }
            out
        }
        emoteImgs.clear()
        emoteImgs.putAll(loaded)
        com.yanchi.music.core.log.YLog.i("danmaku", "表情图加载 ${loaded.size}/${need.size} 张（本地文件）")
    }
    // 图片弹幕的图：站点给的是一个 PNG 地址，必须预载成 ImageBitmap，
    // 否则每帧去请求会卡死（和本地表情图同理）。条数有限（实测一条视频十来张），上限 48 张。
    val dmNetImgs = remember(cues) { HashMap<String, ImageBitmap>() }
    LaunchedEffect(cues) {
        val urls = cues.mapNotNull { it.imageUrl }.distinct().take(48)
        if (urls.isEmpty()) return@LaunchedEffect
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val out = HashMap<String, ImageBitmap>(urls.size)
            for (u in urls) {
                // 下载与站点特例（B 站图床要 Referer）都在 data 层 `DanmakuImage` 里，
                // 界面不再自己开连接、自己拼 UA
                val bytes = com.yanchi.music.data.social.DanmakuImage.bytes(u) ?: continue
                val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                out[u] = bmp.asImageBitmap()
            }
            out
        }
        dmNetImgs.clear()
        dmNetImgs.putAll(loaded)
        com.yanchi.music.core.log.YLog.i("danmaku", "图片弹幕加载 ${loaded.size}/${urls.size} 张（网络）")
    }
    val measurer = rememberTextMeasurer(cacheSize = 512)
    val fontSize = when (sizeLevel) { 0 -> 11.sp; 2 -> 17.sp; else -> 14.sp }
    val style = remember(fontSize) { TextStyle(fontSize = fontSize, color = Color.White) }
    val speedFactor = when (speedLevel) { 0 -> 0.72f; 2 -> 1.35f; else -> 1f }
    val durMs = 9_000f / speedFactor
    val density = androidx.compose.ui.platform.LocalDensity.current

    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val fontSizePx = with(density) { fontSize.toPx() }

        // 轨道分配只做一次，而且**不在这里量文字**：6796 条弹幕一次性 measure 会把主线程卡死
        // （用户说的「弹幕很卡」一半来自这里，另一半来自每帧只走 300ms 一跳的时钟）。
        // 宽度先用字数估：ASCII 约 0.62em，CJK 约 1em，估得偏大一点，宁可少放一条也不叠。
        val schedule = remember(cues, widthPx, heightPx, area, speedFactor, sizeLevel, density.fontScale, dmParts) {
            val t0 = System.nanoTime()
            val laneH = maxOf(fontSizePx * 1.55f, with(density) { 20.dp.toPx() })
            val areaH = heightPx * area.coerceIn(0.2f, 1f)
            val lanes = (areaH / laneH).toInt().coerceAtLeast(1)
            val gap = 12f * density.density
            val laneStart = LongArray(lanes) { Long.MIN_VALUE }
            val laneWidth = FloatArray(lanes)
            val laneOf = IntArray(cues.size)
            fun estimate(text: String): Float {
                var w = 0f
                for (ch in text) {
                    w += if (ch.code < 0x2E80) fontSizePx * 0.62f else fontSizePx
                }
                return w
            }
            // 带表情的那几条按「文字段宽度 + 图宽（约 1.3em）」估，别把图当成 [笑哭] 那几个字算
            fun estimateCue(i: Int): Float {
                val ps = dmParts?.getOrNull(i) ?: return estimate(cues[i].text)
                var w = 0f
                for (p in ps) w += if (p.text != null) estimate(p.text)
                else if (p.url != null) fontSizePx * 1.6f else fontSizePx * 1.3f
                return w
            }
            for (i in cues.indices) {
                val tw = estimateCue(i)
                val t = cues[i].timeMs
                var lane = -1
                for (l in 0 until lanes) {
                    val prevStart = laneStart[l]
                    if (prevStart == Long.MIN_VALUE) { lane = l; break }
                    val prevElapsed = (t - prevStart).toFloat()
                    val prevRight = widthPx - (prevElapsed / durMs) * (widthPx + laneWidth[l]) + laneWidth[l]
                    if (prevRight <= widthPx - gap) { lane = l; break }
                }
                if (lane < 0) {
                    laneOf[i] = -1
                } else {
                    laneOf[i] = lane
                    laneStart[lane] = t
                    laneWidth[lane] = tw
                }
            }
            val dropped = laneOf.count { it < 0 }
            com.yanchi.music.core.log.YLog.i(
                "danmaku", "轨道调度 ${cues.size} 条 -> ${lanes} 轨，画 ${cues.size - dropped} 条，耗时 ${(System.nanoTime() - t0) / 1_000_000}ms"
            )
            Triple(laneOf, laneH, lanes to dropped)
        }
        val laneOf = schedule.first
        val laneH = schedule.second
        val lanes = schedule.third.first
        val dropped = schedule.third.second

        // 诊断：每 3 秒打一次「这一屏画了几条、画一帧多久」，用来验证卡不卡
        val stats = remember(cues) { longArrayOf(0L, 0L, 0L, 0L) } // frames, drawn, costMs, lastLogAt

        Canvas(Modifier.fillMaxSize()) {
            val t0 = System.nanoTime()
            val from = positionMs - durMs.toLong() - 1
            var lo = 0
            var hi = cues.size - 1
            var first = cues.size
            while (lo <= hi) {
                val mid = (lo + hi) / 2
                if (cues[mid].timeMs >= from) { first = mid; hi = mid - 1 } else lo = mid + 1
            }
            var i = first
            var drawn = 0
            while (i < cues.size) {
                val c = cues[i]
                if (c.timeMs > positionMs) break
                val lane = laneOf[i]
                if (lane >= 0) {
                    val elapsed = positionMs - c.timeMs
                    if (elapsed <= durMs) {
                        // 只给真正上屏的这几十条排版，其余不动
                        val parts = dmParts?.getOrNull(i)
                        val top = lane * laneH + 4f
                        if (parts == null) {
                            val layout = measurer.measure(c.text, style)
                            val tw = layout.size.width.toFloat()
                            val x = size.width - (elapsed / durMs) * (size.width + tw)
                            drawText(layout, topLeft = Offset(x, top), alpha = opacity)
                        } else {
                            // 带真表情的一条：先量总宽（TextMeasurer 有缓存，二次 measure 很便宜），
                            // 再从 x 起点一段段画「文字 / 图」
                            var tw = 0f
                            for (p in parts) {
                                tw += if (p.text != null) measurer.measure(p.text, style).size.width.toFloat()
                                else if (p.url != null) fontSizePx * 1.6f else fontSizePx * 1.3f
                            }
                            var x = size.width - (elapsed / durMs) * (size.width + tw)
                            for (p in parts) {
                                val txt = p.text
                                if (txt != null) {
                                    val layout = measurer.measure(txt, style)
                                    drawText(layout, topLeft = Offset(x, top), alpha = opacity)
                                    x += layout.size.width.toFloat()
                                } else {
                                    val img = if (p.url != null) dmNetImgs[p.url] else p.code?.let { emoteImgs[it] }
                                    if (img != null) {
                                        val h = fontSizePx * 1.3f
                                        val w = h * (img.width.toFloat() / img.height.toFloat())
                                        drawImage(
                                            image = img,
                                            dstOffset = IntOffset(x.toInt(), (top - 1f).toInt()),
                                            dstSize = IntSize(w.toInt(), h.toInt()),
                                            alpha = opacity,
                                        )
                                        x += w
                                    } else {
                                        // 图还没读出来：这条先按原文画，别让它凭空消失
                                        val raw = p.raw ?: ""
                                        val layout = measurer.measure(raw, style)
                                        drawText(layout, topLeft = Offset(x, top), alpha = opacity)
                                        x += layout.size.width.toFloat()
                                    }
                                }
                            }
                        }
                        drawn++
                    }
                }
                i++
            }
            stats[0]++
            stats[1] += drawn.toLong()
            stats[2] += (System.nanoTime() - t0) / 1_000_000L
            val now = android.os.SystemClock.uptimeMillis()
            if (now - stats[3] > 3_000L) {
                val frames = stats[0].coerceAtLeast(1)
                com.yanchi.music.core.log.YLog.i(
                    "danmaku",
                    "3s 内帧=$frames 均屏条数=${stats[1] / frames} 均每帧耗时=${"%.2f".format(stats[2].toFloat() / frames)}ms 轨道数=$lanes 丢掉=$dropped",
                )
                stats[0] = 0; stats[1] = 0; stats[2] = 0; stats[3] = now
            }
        }
    }
}

/**
 * 弹幕时钟：自己按屏幕帧率读播放位置，只让这一层重组。
 * 以前调用页用 300ms 定时器刷位置，弹幕是「一顿一顿往前跳」，看着就是卡。
 */
@Composable
fun DanmakuOverlay(
    cues: List<DanmakuCue>,
    enabled: Boolean,
    opacity: Float,
    area: Float,
    sizeLevel: Int,
    speedLevel: Int,
    positionProvider: () -> Long,
    playingProvider: () -> Boolean,
    /** 表情表版本号：弹幕里 `[笑哭]` 这类码要按它切段取图 */
    emoteRev: Int = 0,
    /** 来源平台（bilibili / douyin），决定用哪张表情表 */
    platform: String = "bilibili",
    modifier: Modifier = Modifier,
) {
    if (!enabled || cues.isEmpty()) return
    var ms by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // 位置不直接用播放器报的 currentPosition 当帧值：ExoPlayer 的 currentPosition 是按播放时钟
        // 跳着报的（这台模拟器实测 3 次/秒），弹幕就变成「卡成 PPT」。这里做外推：
        // 锚定一次播放器位置，之后按 SystemClock 自己按帧往前算；播放器报的数跟外推差太多（seek / 重开）
        // 才重新锚定，暂停就用播放器的真实位置。
        var anchorPos = -1L
        var anchorAt = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { }
            val playing = playingProvider()
            val p = positionProvider()
            val now = android.os.SystemClock.uptimeMillis()
            if (!playing) {
                anchorPos = -1L
                if (ms != p) ms = p
                continue
            }
            if (anchorPos < 0L || kotlin.math.abs(p - (anchorPos + (now - anchorAt))) > 300L || p < anchorPos - 100L) {
                anchorPos = p
                anchorAt = now
            }
            val predicted = (anchorPos + (now - anchorAt)).coerceAtLeast(0L)
            if (predicted != ms) ms = predicted
        }
    }
    DanmakuLayer(
        cues = cues,
        positionMs = ms,
        enabled = enabled,
        opacity = opacity,
        area = area,
        sizeLevel = sizeLevel,
        speedLevel = speedLevel,
        emoteRev = emoteRev,
        platform = platform,
        modifier = modifier,
    )
}

/** 底部面板的统一外壳：半透明遮罩 + 圆角底板 + 标题栏 */
@Composable
fun SheetScaffold(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** 横屏时走右侧抽屉：贴屏幕右边、整高、占一半宽，左边留出画面 */
    side: Boolean = false,
    /** 内容自己纵向滚动（设置类面板用）。评论列表是 LazyColumn，不能套 verticalScroll，别开 */
    scrollable: Boolean = false,
    /** 底部额外留白：视频流页弹出时让出 App 自己的底部导航栏 */
    bottomSpace: Dp = 0.dp,
    /** 竖屏也锁 84% 高（评论列表要占满，别让 420dp 的天花板把列表压成一条缝） */
    fullHeight: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    // 之前是 0xF2（95% 不透），视频里白描边的大字会透上评论面板，看着像一块脏斑（0.24.4 真机截图）。
    // 面板就做死的，一点不透。
    val areaColor = Color(0xFF141416)
    // 遮罩单独一层放在最底下：原来遮罩和面板是父子关系（遮罩 clickable(onClose) 在外层），
    // 面板里的列表一拖动就被判定成「点空白关闭」，评论列表因此根本滚不动。
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                // 横屏抽屉不压暗左边画面：抖音是照常亮的，压一层黑看着像「暂停了」
                .background(if (side) Color(0x26000000) else Color(0x99000000))
                .clickable(onClick = onClose),
        )
        Column(
            Modifier
                .then(
                    if (side) {
                        // 抖音是硬贴边直角，没有浮起来的卡片感
                        Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .fillMaxWidth(0.5f)
                    } else {
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            // 可滚动面板给固定高度，内容才滚得起来（以前是 wrap，超出就被底栏吃掉）
                            .then(
                                when {
                                    scrollable -> Modifier.fillMaxHeight(0.84f)
                                    // 评论面板以前也锁死 84%：评论只有几条时，中间一大片空底，
                                    // 用户圈了两次「这块多余留白」（0.24.6 真机截图）。改成「最多 84%、
                                    // 内容少就贴内容」——列表自己 weight(fill=false) 撑到内容高度为止。
                                    fullHeight -> Modifier.heightIn(
                                        max = (LocalConfiguration.current.screenHeightDp * 0.84f).dp,
                                    )
                                    else -> Modifier
                                },
                            )
                            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    }
                )
                .background(areaColor)
                // 键盘弹起时 bottomSpace（默认 92dp，给浮起面板下方的底栏让位）就成了纯空白：
                // 底栏已经被键盘盖住，键盘自己已经把高度垫在下面了。
                .padding(bottom = if (imeOnScreen()) 0.dp else bottomSpace)
                // 键盘上沿 / 导航栏**取并集，不相加**。原来是 `.imePadding()` +
                // `.navigationBarsPadding()` 两条各垫一次：键盘和导航栏同时报 bottom inset 时
                // （vivo 上到手势导航、键盘弹出时导航栏 inset 仍在）输入框下面就会多出一条
                // 导航栏高的空白 —— 就是念澄圈出来的那块（0.24.25 真机截图）。
                // 并集只留其中较大的那个，键盘在就贴键盘上沿，键盘收就贴导航栏。
                .windowInsetsPadding(
                    WindowInsets.ime.union(WindowInsets.navigationBars),
                ),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    color = Color.White,
                    fontSize = 15.sp,
                    textAlign = if (side) androidx.compose.ui.text.style.TextAlign.Center else null,
                    modifier = if (side) Modifier.weight(1f) else Modifier,
                )
                if (!side) Spacer(Modifier.weight(1f))
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, null, tint = Color(0xFF9AA0A6), modifier = Modifier.size(18.dp))
                }
            }
            if (scrollable) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) { content() }
            } else {
                content()
            }
        }
    }
}

/**
 * 评论面板。
 *
 * 现在只有 B 站能免登录读；抖音那条在 [error] 里如实写「要 a_bogus 现签」，
 * 不塞假评论。表情码按 [platform] 翻译成 Unicode，B 站的 `[doge]`、抖音的 `[捂脸]` 都认。
 */
@Composable
fun CommentsPanel(
    /** 横屏走右侧抽屉 */
    side: Boolean = false,
    comments: List<VideoComment>,
    loading: Boolean,
    /** loading 时的一句交代（要开页面现签的源才会给）；null = 只显示圈 */
    waitHint: String? = null,
    error: String?,
    count: Int,
    platform: String,
    onClose: () -> Unit,
    /** 读失败时点一下重来（现签源的失败大多是签名页被占，隔一会儿就能出）；null = 不给按钮 */
    onRetry: (() -> Unit)? = null,
    moreLoading: Boolean = false,
    hasMore: Boolean = false,
    replies: Map<String, List<VideoComment>> = emptyMap(),
    repliesLoading: Set<String> = emptySet(),
    /** 表情包缓存版本：变了就把「码 → 图」重算一次（先用远端，下到本地后自动换成本地文件） */
    emoteRev: Int = 0,
    onLoadMore: () -> Unit = {},
    onLoadReplies: (VideoComment) -> Unit = {},
    onCollapseReplies: (VideoComment) -> Unit = {},
    /** 点头像/昵称进作者主页（B 站用 mid，抖音用 sec_uid） */
    onOpenUser: (VideoComment) -> Unit = {},
    /** 这个源能不能写（发评/回复/点赞）。不能写就把输入框灰掉，别让人写完才失败 */
    canWrite: Boolean = false,
    /** 发评论能不能带图（源的 canPostImages）：不能带就不摆那个图片按钮 */
    canPostImages: Boolean = false,
    /** 这批评论属于哪条视频：切条时把没发出去的草稿图清掉，别串到下一条 */
    ownerKey: String = "",
    /** 正在发（发送按钮转圈、禁用） */
    sending: Boolean = false,
    /** 我赞过的评论 id：心是实心还是空心 */
    liked: Set<String> = emptySet(),
    /** 正在回复谁（空 = 在视频下发新评论） */
    replyToName: String = "",
    onLike: (VideoComment) -> Unit = {},
    /** 点「回复」：把输入框切到回复态；再点一次取消 */
    onReply: (VideoComment) -> Unit = {},
    onCancelReply: () -> Unit = {},
    onSubmit: (String) -> Unit = {},
    /** 带图发：文案 + 图一起交上去（不带的源界面不会走到这里） */
    onSubmitWithImages: (String, List<com.yanchi.music.data.model.CommentImage>) -> Unit = { t, _ -> onSubmit(t) },
) {
    val listState = rememberLazyListState()
    // 滚到倒数第 3 条就静默要下一页；不用「加载更多」按钮，抖音那套手感。
    // 触发只认「用户真的滚了」（first/last visible 变了）：以前用 nearEnd 的 Boolean 当 key，
    // 追加一页后 size 变 → effect 重跑 → 还在底部 → 立刻再要一页，实测 3 分钟自动拉了 1300 条，
    // 这种连环请求也正好容易被 B 站当爬虫（-352）。
    // 发评成功会把新评论插进列表头部，列表整体下移 —— 用户正看着某一条时会觉得"列表自己刷新了"。
    // 这里只在「头部多了 N 条」时把滚动位置补回去，保持视口不动。
    var prevSize by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(comments.size) }
    var prevHead by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(comments.firstOrNull()?.id) }
    androidx.compose.runtime.LaunchedEffect(comments.size, comments.firstOrNull()?.id) {
        val head = comments.firstOrNull()?.id
        val grew = comments.size - prevSize
        if (grew > 0 && head != prevHead && listState.firstVisibleItemIndex > 0) {
            runCatching { listState.scrollToItem(listState.firstVisibleItemIndex + grew) }
            com.yanchi.music.core.log.YLog.i("comments", "头部插入 $grew 条，视口下移 $grew 保持不动")
        }
        prevSize = comments.size
        prevHead = head
    }
    val curComments by rememberUpdatedState(comments)
    val curMore by rememberUpdatedState(moreLoading)
    val curHasMore by rememberUpdatedState(hasMore)
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            (listState.firstVisibleItemIndex to (info.visibleItemsInfo.lastOrNull()?.index ?: -1))
        }.collect { (first, last) ->
            com.yanchi.music.core.log.YLog.i(
                "comments", "scroll first=$first last=$last size=${curComments.size} hasMore=$curHasMore"
            )
            if (curHasMore && !curMore && last >= 0 && last >= curComments.size - 3) onLoadMore()
        }
    }
    // 面板占满 84%，列表用 weight 撑开：以前 LazyColumn 写死 heightIn(max=420.dp)，
    // 在竖屏上只占半屏，用户想「一甩滑到底」时手指往往从列表外面起手，于是被判成点空白关掉（B1）。
    SheetScaffold(
        title = if (count > 0) "评论 $count" else "评论",
        onClose = onClose,
        side = side,
        fullHeight = true,
    ) {
        if (loading) {
            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Palette.Amber, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    // 抖音这类源要开页面现算签名，实测 5–15 秒。只给一个圈，用户会以为卡死了，
                    // 一遍遍关掉再打开——每次关开都是一次新的现签，反而更慢。
                    if (waitHint != null) {
                        Text(
                            waitHint,
                            color = Color(0xFF9AA0A6),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
            }
        } else if (comments.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Forum, null, tint = Color(0xFF6F7278), modifier = Modifier.size(26.dp))
                Spacer(Modifier.height(10.dp))
                Text(error ?: "还没有评论", color = Color(0xFF9AA0A6), fontSize = 13.sp)
                if (error != null && onRetry != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "点这里重试",
                        color = Palette.Amber,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onRetry() }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        } else {
            // 翻页/重试时同一个 rpid / cid 可能进两次，LazyColumn 的 key 一撞就直接抛
            // `Key "…" was already used` 把整个 App 干掉（评论区最容易踩）。渲染前按 id 去重。
            val rows = comments.distinctBy { it.id }
            LazyColumn(
                // fill=false：列表按内容高度长，长到面板上限（84%）才开始滚动。
                // 原来是 fill=true，列表只有几条也把面板拉到 84%，底下全是空。
                Modifier.fillMaxWidth().weight(1f, fill = false),
                state = listState,
            ) {
                items(rows, key = { it.id }) { c ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        val tappable = c.userMid > 0L || c.userSecUid.isNotBlank()
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(Color(0xFF26262B))
                                .clickable(enabled = tappable) { onOpenUser(c) },
                            contentAlignment = Alignment.Center,
                        ) {
                            AsyncImage(
                                model = c.avatar,
                                contentDescription = null,
                                modifier = Modifier.size(32.dp).clip(CircleShape),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                c.user,
                                color = if (tappable) Color(0xFFB9BEC6) else Color(0xFF9AA0A6),
                                fontSize = 11.sp,
                                modifier = Modifier.clickable(enabled = tappable) { onOpenUser(c) },
                            )
                            Spacer(Modifier.height(3.dp))
                            // 表情：有接口真图就画图，没有就留着码（不再用 Unicode 假扮）
                            EmoteText(
                                text = c.text,
                                emotes = remember(c.emotes, emoteRev, c.platform) {
                                    com.yanchi.music.data.source.SourceRegistry.emote(c.platform).merged(c.emotes)
                                },
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp,
                                color = Color(0xFFE8E8EA),
                            )
                            Spacer(Modifier.height(5.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(timeAgo(c.timeSec), color = Color(0xFF6F7278), fontSize = 10.sp)
                                Spacer(Modifier.width(12.dp))
                                // 心：点过就是实心琥珀色。点赞走源的能力接口（点不了时源会回原因），
                                // 界面这里不判断「是哪个平台」
                                val mine = liked.contains(c.id)
                                // 「♥/♡」当按钮太糊（空心那半个字在暗底上几乎看不见），换成图标：
                                // 实心琥珀 = 点过，空心灰 = 没点。点不了时（没登录/源不支持写）也不点亮
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable(enabled = canWrite) { onLike(c) },
                                ) {
                                    Icon(
                                        if (mine) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                        contentDescription = if (mine) "取消点赞" else "点赞",
                                        tint = if (mine) Palette.Amber else Color(0xFF6F7278),
                                        modifier = Modifier.size(11.dp),
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        formatLikes(c.likes),
                                        color = if (mine) Palette.Amber else Color(0xFF6F7278),
                                        fontSize = 10.sp,
                                    )
                                }
                                if (canWrite) {
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        "回复",
                                        color = Color(0xFF6F7278),
                                        fontSize = 10.sp,
                                        modifier = Modifier.clickable { onReply(c) },
                                    )
                                }
                                // 原来只认首屏的 rcount：B 站新版接口大量评论回 rcount=0，
                                // 明明有回复却没有入口（B11-b）。改成「先给入口，点了再探真实条数」：
                                // 有 rcount 就写条数，没有就写「查看回复」，点开空就当场说「没有回复」。
                                run {
                                    val opened = replies[c.rootId] != null
                                    val busy = repliesLoading.contains(c.rootId)
                                    // 没有回复就不给入口：以前 rcount=0 也画「查看回复」，点开空列表更假。
                                    // 只有「接口给了条数」「正在拉」「已经展开」三种情况才出现这一行。
                                    if (busy || opened || c.replyCount > 0) {
                                        Spacer(Modifier.width(14.dp))
                                        Text(
                                            when {
                                                busy -> "加载回复…"
                                                opened -> "收起回复"
                                                else -> "展开 ${c.replyCount} 条回复"
                                            },
                                            color = Palette.Amber,
                                            fontSize = 10.sp,
                                            modifier = Modifier.clickable {
                                                if (busy) Unit
                                                else if (opened) onCollapseReplies(c) else onLoadReplies(c)
                                            },
                                        )
                                    }
                                }
                            }
                            val kids = replies[c.rootId].orEmpty()
                            kids.forEach { r ->
                                Row(
                                    Modifier.fillMaxWidth().padding(top = 8.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    // 层级竖线只占 2dp，不参与对齐：以前回复行没有头像，
                                    // 和主评论并排看分不清谁说的（念澄要「展开回复也显示对应头像」）
                                    Box(
                                        Modifier.width(2.dp).height(20.dp).background(Color(0xFF3A3A40)),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        Modifier.size(20.dp).clip(CircleShape).background(Color(0xFF26262B))
                                            .clickable(enabled = r.userMid > 0L || r.userSecUid.isNotBlank()) { onOpenUser(r) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        AsyncImage(
                                            model = r.avatar,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp).clip(CircleShape),
                                        )
                                    }
                                    Spacer(Modifier.width(7.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row {
                                            Text(
                                                "${r.user}：",
                                                color = Color(0xFFD6D6DA),
                                                fontSize = 12.sp,
                                                lineHeight = 18.sp,
                                                modifier = Modifier.clickable(
                                                    enabled = r.userMid > 0L || r.userSecUid.isNotBlank(),
                                                ) { onOpenUser(r) },
                                            )
                                            EmoteText(
                                                text = r.text,
                                                emotes = remember(r.emotes, emoteRev, r.platform) {
                                                    com.yanchi.music.data.source.SourceRegistry.emote(r.platform).merged(r.emotes)
                                                },
                                                fontSize = 12.sp,
                                                lineHeight = 18.sp,
                                                color = Color(0xFFD6D6DA),
                                            )
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(timeAgo(r.timeSec), color = Color(0xFF6F7278), fontSize = 9.sp)
                                            Spacer(Modifier.width(10.dp))
                                            val kidMine = liked.contains(r.id)
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.clickable(enabled = canWrite) { onLike(r) },
                                            ) {
                                                Icon(
                                                    if (kidMine) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                                    contentDescription = if (kidMine) "取消点赞" else "点赞",
                                                    tint = if (kidMine) Palette.Amber else Color(0xFF6F7278),
                                                    modifier = Modifier.size(10.dp),
                                                )
                                                Spacer(Modifier.width(2.dp))
                                                Text(
                                                    formatLikes(r.likes),
                                                    color = if (kidMine) Palette.Amber else Color(0xFF6F7278),
                                                    fontSize = 9.sp,
                                                )
                                            }
                                            if (canWrite) {
                                                Spacer(Modifier.width(10.dp))
                                                Text(
                                                    "回复",
                                                    color = Color(0xFF6F7278),
                                                    fontSize = 9.sp,
                                                    modifier = Modifier.clickable { onReply(r) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (hasMore || moreLoading) {
                    item {
                        Box(
                            Modifier.fillMaxWidth().height(48.dp)
                                .clickable(enabled = !moreLoading) { onLoadMore() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (moreLoading) {
                                CircularProgressIndicator(color = Palette.Amber, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text("加载更多评论", color = Palette.Amber, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        // 面板里的列表在模拟器上拖不动（拖动会被底下的视频翻页吃掉），
        // 所以除了滚到底自动加载，这里再给一个明确可点的翻页入口。
        if (hasMore || moreLoading) {
            Box(
                Modifier.fillMaxWidth().height(44.dp).clickable(enabled = !moreLoading) { onLoadMore() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (moreLoading) "加载中…" else "加载更多评论",
                    color = Palette.Amber,
                    fontSize = 12.sp,
                )
            }
        }
        // 发评论框：一直留在面板底部（面板是竖屏抽屉，不能让它跟着列表滚走）
        CommentComposer(
            canWrite = canWrite,
            canPostImages = canPostImages,
            sending = sending,
            replyToName = replyToName,
            platform = platform,
            emoteRev = emoteRev,
            ownerKey = ownerKey,
            onCancelReply = onCancelReply,
            onSubmit = onSubmitWithImages,
        )
    }
}

/**
 * 一条评论最多带几张图。
 *
 * 9 不是我们定的：B 站 web 端评论配图上限就是 9 张，超过的被站方拒。
 * 界面按同一个数收，用户选到第 10 张时按钮直接置灰（而不是选完再被服务端退回）。
 */
private const val MAX_COMMENT_IMAGES = 9

/** 界面里的一张贴图：`uri` 给缩略图用，`image` 是交给源的字节与尺寸 */
private class PickedImage(val uri: Uri, val image: com.yanchi.music.data.model.CommentImage)

/**
 * 把相册里选中的一张图读成 [CommentImage]。
 *
 * 长边压到 1080、JPEG 86：B 站图床收原图，但一条评论四张原图会有十几 MB，
 * 在手机流量上是灾难。原图本来就小（没缩放、重压反而更大）时直接用原字节，不做二次压缩。
 */
private fun readCommentImage(
    ctx: android.content.Context,
    uri: Uri,
): com.yanchi.music.data.model.CommentImage? = runCatching {
    val raw = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
    val ow = bounds.outWidth
    val oh = bounds.outHeight
    if (ow <= 0 || oh <= 0) return null
    val scale = minOf(1f, 1080f / maxOf(ow, oh).toFloat())
    val src = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
    val scaled = if (scale >= 1f) src else Bitmap.createScaledBitmap(
        src,
        (ow * scale).toInt().coerceAtLeast(1),
        (oh * scale).toInt().coerceAtLeast(1),
        true,
    )
    val out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, 86, out)
    val jpeg = out.toByteArray()
    val keepRaw = scale >= 1f && raw.size <= jpeg.size
    val mime = if (keepRaw) (ctx.contentResolver.getType(uri) ?: "image/jpeg") else "image/jpeg"
    com.yanchi.music.data.model.CommentImage(
        bytes = if (keepRaw) raw else jpeg,
        mime = mime,
        width = scaled.width,
        height = scaled.height,
    )
}.getOrNull()

/** 键盘是不是在屏上（ime inset 底部大于 0）。用来做「面板与键盘互斥」和「键盘在时不留底栏空隙」 */
@Composable
private fun imeOnScreen(): Boolean =
    androidx.compose.foundation.layout.WindowInsets.ime
        .getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0

/**
 * 底部发评论 / 回复框。
 *
 * 为什么单独一个 composable：这个框要在「回复态」和「发新评论态」之间切换，
 * 文字、提示语、按钮都变，塞在面板里会把那边已经 200 行的 Column 撑得更难读。
 *
 * 登录态检查不放在这里：能不能写由 [canWrite] 决定（来自源的 canWriteComments），
 * 真发出去之后没登录、csrf 过期这些由源回 NeedLogin，界面只负责把话说清。
 */
@Composable
private fun CommentComposer(
    canWrite: Boolean,
    canPostImages: Boolean,
    sending: Boolean,
    replyToName: String,
    platform: String,
    emoteRev: Int,
    ownerKey: String,
    onCancelReply: () -> Unit,
    onSubmit: (String, List<com.yanchi.music.data.model.CommentImage>) -> Unit,
) {
    // 用 TextFieldValue 而不是 String：插表情必须知道光标在哪，插完还要把光标放到码后面，
    // 否则连点两个表情要么全插到末尾、要么覆盖前面的内容。
    var value by remember { mutableStateOf(TextFieldValue("")) }
    var picker by remember { mutableStateOf(false) }

    // ---- 待发图片 ----
    // 图在界面这一层选、读、压好，交给源的是「字节 + 尺寸」；`Uri` 不出这一层（data 层不碰 Android）。
    // 缩略图直接用 Uri 画，省一次解码。
    var pics by remember { mutableStateOf<List<PickedImage>>(emptyList()) }
    var reading by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_COMMENT_IMAGES)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            reading = true
            val made = withContext(Dispatchers.IO) {
                // 已选够就不再加：B 站一条评论上限 9 张，系统选择器也只放 9 张进来，
                // 这里再按剩余额度截一次，防止「先选 7 张、再选时又挑了 9 张」叠成 16 张
                val room = MAX_COMMENT_IMAGES - pics.size
                uris.take(room).mapNotNull { u -> readCommentImage(ctx, u)?.let { PickedImage(u, it) } }
            }
            pics = (pics + made).take(MAX_COMMENT_IMAGES)
            reading = false
        }
    }
    // 切到另一条视频：草稿图和草稿文字一起清掉（否则会把上一条的图带到下一条评论里）
    LaunchedEffect(ownerKey) {
        if (ownerKey.isNotBlank()) {
            if (pics.isNotEmpty()) pics = emptyList()
            if (value.text.isNotEmpty()) value = TextFieldValue("")
        }
    }
    val kb = LocalSoftwareKeyboardController.current
    val replying = replyToName.isNotBlank()
    // 面板和键盘互斥：以前只靠 onFocusChanged 收面板，但「面板开着时点输入框」这条路上
    // 焦点本来就在输入框里、不会产生焦点变化事件，于是面板和键盘同时存在，固定高度相加
    // 把抽屉 84% 的高度撑破、塞不下的部分被裁。改成盯 ime 本身。
    val imeUp = imeOnScreen()
    LaunchedEffect(imeUp) { if (imeUp && picker) picker = false }

    // 表情表跟着平台 + 缓存版本走：图从远端切到本地文件后 rev 会变，这里重取一次
    val emoteGroups = remember(platform, emoteRev) {
        com.yanchi.music.data.source.SourceRegistry.emote(platform).groups()
    }
    val emoteUrls = remember(platform, emoteRev) {
        com.yanchi.music.data.source.SourceRegistry.emote(platform).merged(emptyMap())
    }
    // 文案不再按站写死：谁空就说谁，名字问注册表（未注册的站会被说成「未知」，如实）
    val emoteTip = if (emoteGroups.isEmpty()) {
        val who = com.yanchi.music.data.source.SourceRegistry.label(platform)
        "${who}的表情包要在登录后、或等表拉下来才有"
    } else null

    fun insert(code: String) {
        val r = insertEmote(value.text, value.selection.min, value.selection.max, code) ?: return
        value = TextFieldValue(r.first, selection = TextRange(r.second))
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        if (replying) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("回复 @$replyToName", color = Palette.Amber, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                Text("取消", color = Color(0xFF9AA0A6), fontSize = 11.sp, modifier = Modifier.clickable { onCancelReply() })
            }
        }
        // 已选图片：最多 9 张，一行摆不下（9×52dp 超过屏宽），所以用 FlowRow 自动换行，
        // 不用 Row —— Row 不换行，第 6 张起会被裁到屏幕外面去。
        if (pics.isNotEmpty() || reading) {
            FlowRow(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                pics.forEach { p ->
                    Box {
                        AsyncImage(
                            model = p.uri,
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)),
                        )
                        Box(
                            Modifier.size(16.dp).clip(CircleShape)
                                .background(Color(0xCC000000))
                                .align(Alignment.TopEnd)
                                .clickable(enabled = !sending) {
                                    pics = pics.filter { it !== p }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Close, "移除", tint = Color.White, modifier = Modifier.size(11.dp))
                        }
                    }
                }
                if (reading) {
                    // 读图占位：和缩略图同尺寸，别让这一行在读图时塌成 0 高又弹回来
                    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            color = Palette.Amber,
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = { if (it.text.length <= 500) value = it },
                enabled = canWrite && !sending,
                singleLine = false,
                maxLines = 3,
                modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                    .background(Color(0xFF1E1E23), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .onFocusChanged { if (it.isFocused) picker = false },
                textStyle = TextStyle(color = Color(0xFFE8E8EA), fontSize = 13.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Palette.Amber),
                decorationBox = { inner ->
                    if (value.text.isEmpty()) {
                        Text(
                            when {
                                !canWrite -> "这个源还不支持发评论"
                                replying -> "回复 @$replyToName…"
                                else -> "说点什么…"
                            },
                            color = Color(0xFF6F7278),
                            fontSize = 13.sp,
                        )
                    }
                    inner()
                },
            )
            if (canWrite) {
                // 选图（只有声明了 canPostImages 的源才有）：走系统相册，多选
                if (canPostImages) {
                    Spacer(Modifier.width(4.dp))
                    Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !sending && !reading &&
                                pics.size < MAX_COMMENT_IMAGES) {
                                picker = false
                                kb?.hide()
                                photoPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Image,
                            "图片",
                            tint = if (pics.size < MAX_COMMENT_IMAGES) Color(0xFF9AA0A6) else Color(0xFF4A4A52),
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (picker) Color(0xFF33333B) else Color.Transparent)
                        .clickable(enabled = !sending) {
                            picker = !picker
                            // 面板和键盘不叠着占屏：开面板就收键盘，点输入框再抬起来
                            if (picker) kb?.hide()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.SentimentSatisfied,
                        "表情",
                        tint = if (picker) Palette.Amber else Color(0xFF9AA0A6),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            // 只有图没文字也能发（B 站允许纯图评论）
            val canSend = canWrite && !sending && !reading && (value.text.isNotBlank() || pics.isNotEmpty())
            Box(
                Modifier.height(38.dp).widthIn(min = 60.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (canSend) Palette.Amber else Color(0xFF2A2A30))
                    .clickable(enabled = canSend) {
                        onSubmit(value.text, pics.map { it.image })
                        value = TextFieldValue("")
                        pics = emptyList()
                        picker = false
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (sending) {
                    CircularProgressIndicator(color = Color(0xFF101014), modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Text(
                        "发送",
                        color = if (canSend) Color(0xFF101014) else Color(0xFF6F7278),
                        fontSize = 13.sp,
                    )
                }
            }
        }
        // 表情面板：与 [EmotePicker] 同高的区域，弹在输入行下方，不挤压上面的评论列表
        if (picker) {
            Spacer(Modifier.height(6.dp))
            EmotePicker(
                groups = emoteGroups,
                urls = emoteUrls,
                onPick = { insert(it) },
                tip = emoteTip,
            )
        }
    }
}

/**
 * 播放设置面板：对齐参考图那一列。
 *
 * - 定时关闭：到点暂停
 * - 播放设置：自动连播 / 重播当前 / 播完暂停，单选
 * - 弹幕设置：开关、不透明度、显示区域、字号、速度（都是真生效的参数）
 * - 后台音频：关掉就切后台即停
 * - 后台小窗：系统画中画没接，写「未接入」，不给假开关
 * - 自动旋转：关掉后横竖由手动决定，不再跟着片子转
 */
@Composable
fun VideoSettingsPanel(
    danmakuOn: Boolean,
    danmakuOpacity: Float,
    danmakuArea: Float,
    danmakuSize: Int,
    danmakuSpeed: Int,
    onToggleDanmaku: () -> Unit,
    onOpacity: (Float) -> Unit,
    onArea: (Float) -> Unit,
    onSize: (Int) -> Unit,
    onSpeed: (Int) -> Unit,
    onClose: () -> Unit,
    /** 播放设置（0.16.3 从「我的 → 设置 → 视频播放」搬回播放器里，这里才是调它的地方） */
    timerMin: Int = 0,
    autoNext: Boolean = false,
    repeat: Boolean = false,
    pauseAtEnd: Boolean = false,
    bgAudio: Boolean = true,
    autoRotate: Boolean = true,
    onTimer: (Int) -> Unit = {},
    onEndAction: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> },
    onBgAudio: () -> Unit = {},
    onAutoRotate: (Boolean) -> Unit = {},
    /** 打开总线调试面板（B0）。默认空实现——别的调用处不放这个入口 */
    onOpenBus: () -> Unit = {},
    /** 横屏走右侧抽屉 */
    side: Boolean = false,
) {
    // 这是「设置」，不是「弹幕设置」：上面放播放相关的，弹幕参数放下面一节，
    // 因为不透明度/显示区域/字号还是得对着画面调才看得见。
    // 弹幕那几项折起来：一页平铺在竖屏会把「移动速度」顶到屏幕外（图3 就是这个样子）
    var danmakuOpen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    SheetScaffold(
        title = "设置",
        onClose = onClose,
        side = side,
        scrollable = true,
        // 视频流页底部有一条 App 自己的导航栏，不让出来就被它吃掉最后两行
        bottomSpace = if (side) 0.dp else 92.dp,
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // 横屏时原来面板拉满 2800px，滑块被拉成一条永不匹配的长条；这里限宽居中
            // 滚动交给 SheetScaffold（scrollable = true 已经包了一层 verticalScroll）。
            // 这里再包一层会嵌套打架：内层吃掉手势但不移动，外层永远滚不到下面，
            // 「显示区域」就被裁在屏幕外，点不到等于没做这个功能。
            Column(Modifier.fillMaxWidth().widthIn(max = 520.dp).heightIn(max = 520.dp)) {
                SettingLabel("定时关闭")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("关" to 0, "15" to 15, "30" to 30, "60" to 60).forEach { (label, v) ->
                        SmallChip(label, selected = timerMin == v) { onTimer(v) }
                    }
                }
                SettingLabel("播完怎么办")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallChip("自动连播", selected = autoNext) { onEndAction(true, false, false) }
                    SmallChip("重播当前", selected = repeat) { onEndAction(false, true, false) }
                    SmallChip("播完暂停", selected = pauseAtEnd) { onEndAction(false, false, true) }
                }
                SwitchRow("后台音频", bgAudio, { onBgAudio() })
                SwitchRow("自动旋转", autoRotate, { onAutoRotate(!autoRotate) })
                // 弹幕设置：默认收起，点开才铺开四项，和抖音那种二级入口一致
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { danmakuOpen = !danmakuOpen }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("弹幕设置", color = Color.White, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Text(if (danmakuOpen) "收起" else "展开", color = Color(0xFF9AA0A6), fontSize = 12.sp)
                }
                // 显示区域常显、不塞进折叠：折叠里的项在 540×960 上要滚动才够得着，
                // 而它是「四条里最该被调的那一项」（轨数由它算），滚不到就等于没做
                SettingLabel("显示区域")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("1/4 屏" to 0.25f, "1/2 屏" to 0.5f, "全屏" to 1f).forEach { (label, v) ->
                        SmallChip(label, selected = kotlin.math.abs(danmakuArea - v) < 0.01f) { onArea(v) }
                    }
                }
                if (danmakuOpen) {
                SwitchRow("弹幕", danmakuOn, { onToggleDanmaku() })
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("不透明度", color = Color(0xFFB9BCC2), fontSize = 12.sp, modifier = Modifier.width(64.dp))
                    AmberSlider(
                        value = danmakuOpacity,
                        range = 0.2f..1f,
                        onChange = onOpacity,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(danmakuOpacity * 100).toInt()}%",
                        color = Color(0xFF9AA0A6),
                        fontSize = 11.sp,
                        modifier = Modifier.width(44.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    )
                }
                SettingLabel("字号")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("小" to 0, "适中" to 1, "大" to 2).forEach { (label, v) ->
                        SmallChip(label, selected = danmakuSize == v) { onSize(v) }
                    }
                }
                SettingLabel("移动速度")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("慢" to 0, "中" to 1, "快" to 2).forEach { (label, v) ->
                        SmallChip(label, selected = danmakuSpeed == v) { onSpeed(v) }
                    }
                }
                }
                Spacer(Modifier.height(10.dp))
                // 调试入口：总线面板是 B0 验收的一半，放在设置最底部，不占播放操作的位置
                SettingLabel("调试")
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenBus() }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("数据总线", color = Color.White, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Text("订阅者 / 最近 200 条", color = Color(0xFF9AA0A6), fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * 自绘滑杆。
 *
 * 原来用 M3 的 Slider：横屏被拉满整屏、thumb 与百分比对不上（截图里 36% 的橙色段只占十分之一个轨道，
 * 末端还挂着一颗停止点），原因是它的轨道宽度按面板宽度算、又受主题的 secondaryContainer 影响。
 * 这里自己量宽度：轨道宽度 - thumb 直径 = 可走范围，thumb 的位置和百分比用同一个 fraction。
 */
@Composable
fun AmberSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fraction = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    BoxWithConstraints(
        modifier.height(32.dp).pointerInput(Unit) {
            detectTapGestures { offset ->
                val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                onChange(range.start + f * (range.endInclusive - range.start))
            }
        }.pointerInput(Unit) {
            detectHorizontalDragGestures { change, _ ->
                val f = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                onChange(range.start + f * (range.endInclusive - range.start))
            }
        },
    ) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val thumbR = with(density) { 8.dp.toPx() }
        val trackH = with(density) { 5.dp.toPx() }
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val usable = (w - thumbR * 2).coerceAtLeast(1f)
            val cx = thumbR + usable * fraction
            val cy = size.height / 2f
            drawRoundRect(
                color = Color(0xFF3C3C44),
                topLeft = Offset(thumbR, cy - trackH / 2),
                size = Size(usable, trackH),
                cornerRadius = CornerRadius(trackH / 2),
            )
            drawRoundRect(
                color = Palette.Amber,
                topLeft = Offset(thumbR, cy - trackH / 2),
                size = Size((cx - thumbR).coerceAtLeast(0f), trackH),
                cornerRadius = CornerRadius(trackH / 2),
            )
            drawCircle(color = Color.White, radius = thumbR, center = Offset(cx, cy))
            drawCircle(color = Palette.Amber, radius = thumbR - 2.5f, center = Offset(cx, cy))
        }
    }
}

@Composable
private fun SettingLabel(text: String) {
    Text(
        text,
        color = Color(0xFF9AA0A6),
        fontSize = 11.sp,
        modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp),
    )
}

@Composable
private fun SmallChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        color = if (selected) Color.White else Color(0xFFB9BCC2),
        fontSize = 12.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Palette.Amber else Color(0x1AFFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: ((Boolean) -> Unit)?, note: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = if (onChange == null) Color(0xFF6F7278) else Color.White, fontSize = 13.sp)
            if (note != null) Text(note, color = Color(0xFF6F7278), fontSize = 10.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = onChange != null)
    }
}

private fun timeAgo(sec: Long): String {
    if (sec <= 0L) return ""
    val diff = System.currentTimeMillis() / 1000 - sec
    return when {
        diff < 3600 -> "${diff / 60} 分钟前"
        diff < 86400 -> "${diff / 3600} 小时前"
        diff < 86400 * 30 -> "${diff / 86400} 天前"
        else -> "${diff / (86400 * 30)} 个月前"
    }
}

private fun formatLikes(n: Int): String = when {
    n >= 10_000 -> String.format("%.1f万", n / 10_000f)
    n >= 1_000 -> String.format("%.1fk", n / 1_000f)
    else -> n.toString()
}

/**
 * 视频社交状态的一束：弹幕、评论、四个设置。播放页和视频流都按这一份读，
 * 免得每个 Composable 都挂十几个参数（那正是这轮在拆的毛病）。
 */
data class MvSocialUi(
    val danmaku: List<DanmakuCue> = emptyList(),
    /** 这批弹幕/评论属于哪条（`<mvId>:<cid>` / `<mvId>`）；切条时界面拿它判断要不要重拉 */
    val danmakuFor: String = "",
    val commentsFor: String = "",
    val comments: List<VideoComment> = emptyList(),
    val commentsLoading: Boolean = false,
    val commentsError: String? = null,
    val commentCount: Int = 0,
    val commentsOpen: Boolean = false,
    val commentsMore: Boolean = false,
    val commentsHasMore: Boolean = false,
    val replies: Map<String, List<VideoComment>> = emptyMap(),
    val repliesLoading: Set<String> = emptySet(),
    /** 表情包缓存版本（见 EmotePacks）：变了就重算「码 → 图」 */
    val emoteRev: Int = 0,
    val danmakuOn: Boolean = true,
    val danmakuOpacity: Float = 0.9f,
    val danmakuArea: Float = 0.25f,
    val danmakuSize: Int = 1,
    val danmakuSpeed: Int = 1,
    val timerMin: Int = 0,
    val autoNext: Boolean = false,
    val repeat: Boolean = false,
    val pauseAtEnd: Boolean = false,
    val bgAudio: Boolean = true,
    val smallWindow: Boolean = false,
    val autoRotate: Boolean = true,
    /** 来源平台（bilibili / douyin）：弹幕与评论表情按平台各自的码表 */
    val platform: String = "bilibili",
    /** 这个源能不能写评论（发评 / 回复 / 点赞）：由源的 canWriteComments 来，界面不按平台名判断 */
    val canWriteComments: Boolean = false,
    /** 这个源的评论要开页面现签（抖音）：面板 loading 时写一句耗时预期 */
    val commentsNeedPage: Boolean = false,
    /** 这个源发评论能不能带图（B 站能）：界面据此摆不摆图片按钮 */
    val canPostImages: Boolean = false,
    val commentSending: Boolean = false,
    val commentLiked: Set<String> = emptySet(),
    val replyRoot: String = "",
    val replyToName: String = "",
)

/** 对应的回调束；没接的地方给空实现，默认就是「什么也不做」 */
data class MvSocialActions(
    val onOpenComments: () -> Unit = {},
    val onCloseComments: () -> Unit = {},
    val onLoadMoreComments: () -> Unit = {},
    /** 评论读失败后点重试（现签源重来一次） */
    val onRetryComments: () -> Unit = {},
    val onLoadReplies: (VideoComment) -> Unit = {},
    val onCollapseReplies: (VideoComment) -> Unit = {},
    val onOpenUser: (VideoComment) -> Unit = {},
    /** 点赞 / 回复 / 取消回复 / 发评论 */
    val onLikeComment: (VideoComment) -> Unit = {},
    val onReplyComment: (VideoComment) -> Unit = {},
    val onCancelReply: () -> Unit = {},
    val onSubmitComment: (String, List<com.yanchi.music.data.model.CommentImage>) -> Unit =
        { _, _ -> },
    val onToggleDanmaku: () -> Unit = {},
    val onDanmakuOpacity: (Float) -> Unit = {},
    val onDanmakuArea: (Float) -> Unit = {},
    val onDanmakuSize: (Int) -> Unit = {},
    val onDanmakuSpeed: (Int) -> Unit = {},
    val onTimer: (Int) -> Unit = {},
    val onEndAction: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> },
    val onBgAudio: () -> Unit = {},
    val onAutoRotate: (Boolean) -> Unit = {},
    /** 自动连播到下一支；没有下一条就关掉播放页 */
    val onAutoNext: () -> Unit = {},
    val onTimerUp: () -> Unit = {},
)


