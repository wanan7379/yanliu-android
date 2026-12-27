package com.yanchi.music.ui.screens.player

import android.content.res.Configuration
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import android.content.ContextWrapper
import android.content.Context
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.core.lyrics.LrcParser
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.theme.Palette
import com.yanchi.music.ui.components.verticalSwipeSwitch
import com.yanchi.music.ui.theme.PlayerPalette

@Composable
internal fun LyricPlaceholder(loading: Boolean, live: Boolean = false) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            // 直播流本来就没有歌词，说「暂无歌词」会让人以为这首歌缺数据、还能等出来
            text = when {
                live -> "直播流没有歌词"
                loading -> "歌词加载中…"
                else -> "该曲暂无歌词"
            },
            fontSize = 14.sp,
            color = PlayerPalette.TextTertiary,
        )
    }
}

/**
 * 滚动歌词：当前行放大高亮并停在中间，前后行淡出，上下边缘渐变遮罩，不套卡片底色。
 */
@Composable
internal fun LyricView(
    lines: List<LyricLine>,
    positionMs: Long,
    isPlaying: Boolean,
    align: TextAlign,
    activeSize: TextUnit,
    neighborSize: TextUnit,
    farSize: TextUnit,
    activeColor: Color,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val current = LrcParser.indexAt(lines, positionMs)

    // 500ms 的轮询粒度对「逐字填充」来说太粗，这里在两次采样之间按帧自己推进时钟，
    // 行切换仍以真实 position 为准，所以不会漂
    var baseMs by remember { mutableFloatStateOf(positionMs.toFloat()) }
    var baseNanos by remember { mutableFloatStateOf(System.nanoTime().toFloat()) }
    var smoothMs by remember { mutableFloatStateOf(positionMs.toFloat()) }
    LaunchedEffect(positionMs) {
        val jump = kotlin.math.abs(positionMs - smoothMs)
        // 拖动进度条时 position 是真跳变，平滑时钟必须当帧吸附过去；
        // 否则会拿旧位置先画一帧逐字进度，看起来就是「染色和歌词打架、来回闪」
        if (jump > 600f) smoothMs = positionMs.toFloat()
        baseMs = positionMs.toFloat()
        baseNanos = System.nanoTime().toFloat()
    }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            withFrameNanos { now ->
                smoothMs = baseMs + (now - baseNanos.toLong()) / 1_000_000f
            }
        }
    }

    // 拖远距离时用无动画的 scrollToItem：跨十几行做平滑滚动会追着跑，观感就是歌词在打架。
    // 只有一行一行地唱过去才用 animateScrollToItem
    var lastCurrent by remember { mutableIntStateOf(-1) }
    LaunchedEffect(current) {
        if (current < 0) return@LaunchedEffect
        if (lastCurrent >= 0 && kotlin.math.abs(current - lastCurrent) > 2) {
            listState.scrollToItem(current)
        } else {
            listState.animateScrollToItem(current)
        }
        lastCurrent = current
    }

    BoxWithConstraints(modifier = modifier.edgeFade()) {
        val half = maxHeight * 0.4f
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = half, bottom = half),
        ) {
            itemsIndexed(lines) { i, line ->
                val active = i == current
                val near = kotlin.math.abs(i - current) == 1
                // 硬切是上一版最大的观感问题：字号和透明度都做插值，行切换才是「推上去」而不是「跳上去」
                val appear by animateFloatAsState(
                    targetValue = when {
                        active -> 1f
                        near -> 0.55f
                        else -> 0.26f
                    },
                    animationSpec = tween(320, easing = FastOutSlowInEasing),
                    label = "lyricAlpha$i",
                )
                val sizeSp by animateFloatAsState(
                    targetValue = when {
                        active -> activeSize.value
                        near -> neighborSize.value
                        else -> farSize.value
                    },
                    animationSpec = tween(320, easing = FastOutSlowInEasing),
                    label = "lyricSize$i",
                )
                val weight = if (active) FontWeight.Bold else FontWeight.Normal

                val start = line.timeMs
                val end = lines.getOrNull(i + 1)?.timeMs?.takeIf { it > start } ?: (start + 4000L)
                // 严格按该行时长推进：走到 1 正好是下一行的时间点，不会「没唱完就跳」
                val progress = if (active) {
                    ((smoothMs - start) / (end - start).toFloat()).coerceIn(0f, 1f)
                } else if (i < current) 1f else 0f

                // 译文与原文**同屏上下两行**（汽水音乐、网易云自己的歌词页都这么做）：
                // 拼成一行会在中英混排时撑爆换行，而且逐字染色没法只染原文。
                // 译文不参与逐字进度，只用同一个 appear 透明度跟着淡入淡出。
                val tr = line.translation
                if (tr.isNullOrBlank()) {
                    KaraokeLine(
                        text = line.text,
                        progress = progress,
                        fontSize = sizeSp.sp,
                        color = activeColor,
                        dimAlpha = appear,
                        weight = weight,
                        align = align,
                        verticalPad = if (active) 12.dp else 8.dp,
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (align == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start,
                    ) {
                        KaraokeLine(
                            text = line.text,
                            progress = progress,
                            fontSize = sizeSp.sp,
                            color = activeColor,
                            dimAlpha = appear,
                            weight = weight,
                            align = align,
                            verticalPad = if (active) 12.dp else 8.dp,
                        )
                        Text(
                            text = tr,
                            fontSize = (sizeSp * 0.72f).sp,
                            color = activeColor.copy(alpha = 0.62f),
                            fontWeight = FontWeight.Normal,
                            textAlign = align,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer { alpha = appear }
                                .padding(start = 24.dp, end = 24.dp, bottom = if (active) 12.dp else 8.dp),
                        )
                    }
                }
            }
        }
    }
}


/**
 * 边缘渐隐：把这一层自己画的内容在上下两侧擦淡，削的是透明度，不是盖一层颜色，
 * 所以底下的封面/渐变怎么变都不会露出一块矩形暗块。
 */
internal fun Modifier.edgeFade(top: Dp = 96.dp, bottom: Dp = 96.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (size.height <= 0f) return@drawWithContent
        val t = (top.toPx() / size.height).coerceIn(0f, 0.5f)
        val b = 1f - (bottom.toPx() / size.height).coerceIn(0f, 0.5f)
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                t to Color.Black,
                b to Color.Black,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/**
 * 一行歌词画两遍：底下是「还没唱到」的暗色，上面按进度裁一刀亮色。
 * 亮色从第一个字往右长，到 progress=1 正好铺满整行 —— 就是汽水那种从字头亮到句尾的手感。
 */
@Composable
internal fun KaraokeLine(
    text: String,
    progress: Float,
    fontSize: TextUnit,
    color: Color,
    dimAlpha: Float,
    weight: FontWeight,
    align: TextAlign,
    verticalPad: Dp,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = verticalPad),
    ) {
        Text(
            text = text,
            fontSize = fontSize,
            lineHeight = fontSize * 1.45f,
            fontWeight = weight,
            color = color.copy(alpha = dimAlpha * 0.5f),
            textAlign = align,
            modifier = Modifier.fillMaxWidth(),
        )
        // 逐字推进必须按「视觉行」算：一行歌词被折成两行时，拿整个 Box 宽度裁一刀，
        // 第二行会从它自己的左边界再裁一次，看起来就是染色断在中间、和第一行对不上。
        var laid by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
        Text(
            text = text,
            fontSize = fontSize,
            lineHeight = fontSize * 1.45f,
            fontWeight = weight,
            color = color.copy(alpha = (dimAlpha + 0.35f).coerceAtMost(1f)),
            textAlign = align,
            onTextLayout = { laid = it },
            modifier = Modifier
                .fillMaxWidth()
                .drawWithContent {
                    val p = progress.coerceIn(0f, 1f)
                    val lr = laid
                    if (p >= 1f || lr == null) { drawContent(); return@drawWithContent }
                    if (p <= 0f) return@drawWithContent
                    // 一行一算：先累出整段像素总宽，再按视觉行切，折行后的第二行才不会画歪
                    val widths = (0 until lr.lineCount).map { lr.getLineRight(it) - lr.getLineLeft(it) }
                    val total = widths.sum()
                    if (total <= 0f) return@drawWithContent
                    val target = total * p
                    val clip = android.graphics.Path()
                    var acc = 0f
                    for (i in 0 until lr.lineCount) {
                        val rem = target - acc
                        if (rem <= 0f) break
                        val take = minOf(widths[i], rem)
                        val left = lr.getLineLeft(i)
                        clip.addRect(
                            left, lr.getLineTop(i),
                            left + take, lr.getLineBottom(i),
                            android.graphics.Path.Direction.CW
                        )
                        acc += widths[i]
                    }
                    val canvas = drawContext.canvas
                    val native = canvas.nativeCanvas
                    val sc = native.save()
                    native.clipPath(clip)
                    drawContent()
                    native.restoreToCount(sc)
                },
        )
    }
}

/**
 * 把时间吸到它所属那一句的开头。超过 5 秒的偏差就不吸（说明落点在句外/没歌词），
 * 否则拖到后半段会被 A 到第一句去，比不吸更烦人。
 */
internal fun snapToLineStart(lines: List<LyricLine>, t: Long): Long? {
    if (lines.isEmpty()) return null
    val idx = lines.indexOfLast { it.timeMs <= t }
    if (idx < 0) return null
    val start = lines[idx].timeMs
    // 按「这一句在屏幕上停留的时间段」判断，而不是固定秒数阈值：
    // 长句可以停七八秒，用 5 秒硬阈值会把长句里的大半段排除在外，那是假吸附
    val end = lines.getOrNull(idx + 1)?.timeMs ?: (start + 6_000L)
    return if (t < end) start else null
}

