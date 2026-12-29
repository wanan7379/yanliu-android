package com.yanchi.music.ui.screens.mv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.yanchi.music.data.model.DanmakuCue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
