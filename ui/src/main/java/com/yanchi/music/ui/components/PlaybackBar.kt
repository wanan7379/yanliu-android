package com.yanchi.music.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.core.log.YLog
import com.yanchi.music.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt


/**
 * 拖动位移 -> 时间增量。**相对**的：以「按下时播到哪」为基准，不是直接把手指位置映射成全片时间。
 *
 * 位移小时按细颗粒走（2% 轨道 ≈ 全片 0.22%），位移大时指数加速，拖满整条才走完整片时长。
 * 这就是「小浮动只回拨一点点、大浮动才跳到对应时间点」的实现；上面漂浮的时间胶囊照旧按整秒吸附。
 */
internal fun scrubDeltaMs(dragPx: Float, widthPx: Float, totalMs: Long): Long {
    val w = widthPx.coerceAtLeast(1f)
    val n = dragPx / w
    val mag = abs(n).coerceAtMost(1.5f).toDouble().pow(1.6)
    val v = totalMs.toDouble() * mag
    return if (n < 0f) -v.toLong() else v.toLong()
}

/** 目标时间夹到 [0, total] 并按步长吸附（默认整秒），端点单独认 */
internal fun snapMs(ms: Long, stepMs: Long, totalMs: Long): Long {
    if (ms <= 0L) return 0L
    if (ms >= totalMs) return totalMs
    val step = stepMs.coerceAtLeast(1L)
    return ((ms + step / 2) / step) * step
}


/**
 * 播放进度条：拖动时按秒吸附，松手才真正 seek（拖动中 seek 会把播放器拖成碎片请求）。
 * 拖动过程中显示的是被拖到的那个整秒，不是播放器实时位置。
 */
@Composable
fun SeekRow(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragMs by remember { mutableLongStateOf(0L) }
    val total = durationMs.coerceAtLeast(1L)
    val shown = if (dragging) dragMs else positionMs.coerceIn(0L, total)
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            com.yanchi.music.ui.format.formatPlayTime(shown),
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.9f),
            modifier = Modifier.width(46.dp),
        )
        Slider(
            value = shown.toFloat(),
            valueRange = 0f..total.toFloat(),
            onValueChange = { v ->
                dragging = true
                // 吸附到整秒：拖到 12.6 秒就认 13 秒，别给播放器塞 12637 这种毫秒
                dragMs = (v / 1000f).roundToInt().toLong() * 1000L
            },
            onValueChangeFinished = {
                val target = dragMs
                dragging = false
                if (target > 0) onSeek(target)
            },
            colors = SliderDefaults.colors(
                thumbColor = Palette.Amber,
                activeTrackColor = Palette.Amber,
                inactiveTrackColor = Color.White.copy(alpha = 0.22f),
            ),
            modifier = Modifier.weight(1f),
        )
        Text(
            com.yanchi.music.ui.format.formatPlayTime(total),
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.9f),
            modifier = Modifier.width(46.dp),
        )
    }
}

/**
 * 抖音式的细进度条：贴着页面底部的一条细线，不铺黑色遮罩、不带按钮行。
 * 平时只显示「已播到哪」；手指横向拖动才把时间胶囊浮出来，松手才 seek。
 * 拖动按整秒吸附，和播放器那边保持同一套口径。
 */
@Composable
fun ThinSeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    playedColor: Color = Palette.Amber,
    stepMs: Long = 1000L,
    // 左右留白：贴着屏幕边的那一两毫米，手指压上去掌心会先碰到系统手势区，
    // 拖不到真正的 0% / 100%。留出来一段，视觉上也更像汽水那样不顶格。
    horizontalInset: androidx.compose.ui.unit.Dp = 12.dp,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragMs by remember { mutableLongStateOf(0L) }
    // 按下那一刻播到哪：相对拖动的基准；用 rememberUpdatedState 保证拿到的是最新位置
    val livePos by rememberUpdatedState(positionMs)
    var anchorMs by remember { mutableLongStateOf(0L) }
    var startX by remember { mutableFloatStateOf(0f) }
    val total = durationMs.coerceAtLeast(1L)
    val shown = if (dragging) dragMs else positionMs.coerceIn(0L, total)
    val frac = (shown.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    // 按下→松手 的张开程度：不是「突然变粗」，是一段 180ms 的过渡，
    // 轨道加厚 + 时间胶囊出现 + 指头下面垫一圈淡光，松手再收回去
    val grow by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(180),
        label = "thin-seek-grow",
    )

    Box(
        modifier
            .fillMaxWidth()
            .height(22.dp)
            // 留白放在 pointerInput 之前：触摸区、画线、拖动映射三处共用同一个内框，
            // 不会出现「看着拖到底了、实际还差几十毫秒」这种错位。
            .padding(horizontal = horizontalInset)
            .pointerInput(total, stepMs) {
                // 手指一按下就进入「张开的」交互态（点一下也张开，看得见自己在按哪），
                // 松手才回到细条。拖动仍是相对移动：小幅只微调，大幅才大步走。
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    dragging = true
                    anchorMs = livePos.coerceIn(0L, total)
                    startX = down.position.x
                    dragMs = anchorMs
                    var moved = false
                    var lifted = false
                    while (!lifted) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            lifted = true
                            break
                        }
                        val dx = change.position.x - startX
                        if (!moved && kotlin.math.abs(dx) > viewConfiguration.touchSlop) moved = true
                        if (moved) {
                            dragMs = snapMs(
                                anchorMs + scrubDeltaMs(dx, size.width.toFloat(), total),
                                stepMs, total,
                            )
                            change.consume()
                        }
                    }
                    dragging = false
                    // 纯点按不 seek；拖过才落点，避免「想看一下位置」被当成跳转
                    if (moved) onSeek(dragMs.coerceIn(0L, total))
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // 条本身只有 2dp，按下时在它周围垫一层半透明的「抓握区」，
            // 高度跟着 grow 长起来，手指看得见自己压在多宽的范围里
            val barH = (2f + 4f * grow).dp.toPx()
            val cy = size.height - barH / 2f
            if (grow > 0.01f) {
                val haloH = (barH + 12.dp.toPx() * grow)
                drawRoundRect(
                    color = playedColor.copy(alpha = 0.10f * grow),
                    topLeft = androidx.compose.ui.geometry.Offset(0f, cy - haloH / 2f),
                    size = androidx.compose.ui.geometry.Size(size.width, haloH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(haloH / 2f),
                )
                // 已播部分外面再套一圈更亮的描边，表示「这一段已经看过」
                drawRoundRect(
                    color = playedColor.copy(alpha = 0.16f * grow),
                    topLeft = androidx.compose.ui.geometry.Offset(0f, cy - barH / 2f),
                    size = androidx.compose.ui.geometry.Size(size.width * frac, barH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2f),
                )
            }
            drawRoundRect(
                color = Color.White.copy(alpha = 0.18f),
                topLeft = androidx.compose.ui.geometry.Offset(0f, cy - barH / 2f),
                size = androidx.compose.ui.geometry.Size(size.width, barH),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2f),
            )
            drawRoundRect(
                color = playedColor,
                topLeft = androidx.compose.ui.geometry.Offset(0f, cy - barH / 2f),
                size = androidx.compose.ui.geometry.Size(size.width * frac, barH),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2f),
            )
            if (grow > 0.01f) {
                val r = (2f + 3f * grow).dp.toPx()
                drawCircle(
                    color = playedColor.copy(alpha = 0.35f * grow),
                    radius = r * 2.2f,
                    center = androidx.compose.ui.geometry.Offset(size.width * frac, cy),
                )
                drawCircle(
                    color = Color.White,
                    radius = r,
                    center = androidx.compose.ui.geometry.Offset(size.width * frac, cy),
                )
            }
        }
        if (dragging) {
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = (-22).dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(com.yanchi.music.ui.format.formatPlayTime(dragMs), fontSize = 11.sp, color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                Text(" / ${com.yanchi.music.ui.format.formatPlayTime(total)}", fontSize = 11.sp, color = Color.White.copy(alpha = 0.6f))
            }
        }
    }
}

/**
 * 自研播放器的进度条，照抖音全屏播放器（图三）的样子做的：
 * 上面一行「00:58 / 05:14」，下面一条灰轨，已播部分白色，圆点白色；
 * 拖动时圆点变大、上面的时间跟着走，松手才 seek。
 *
 * 吸附：按整秒跳，和音乐播放器拖歌词吸到句首是同一个思路，只是把"句首"换成"整秒"。
 * 拖动中只显示被拖到的那个整秒，播放器位置等松手再动。
 */
@Composable
fun PlayerSeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /** 吸附步长，默认整秒；长视频可以按调用方需要调大 */
    stepMs: Long = 1000L,
    /** 拖动过程中回调：调用方用它重置「多久没操作」的计时，别让控件在手里自己消失 */
    onInteract: (() -> Unit)? = null,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragMs by remember { mutableLongStateOf(0L) }
    val livePos by rememberUpdatedState(positionMs)
    var anchorMs by remember { mutableLongStateOf(0L) }
    var startX by remember { mutableFloatStateOf(0f) }
    val total = durationMs.coerceAtLeast(1L)
    val shown = if (dragging) dragMs else positionMs.coerceIn(0L, total)
    val frac = (shown.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    // 和细条同一套：按下展开 180ms，松手收回；不是硬跳成另一根条
    val grow by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(180),
        label = "mv-seek-grow",
    )

    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                com.yanchi.music.ui.format.formatPlayTime(shown),
                fontSize = 15.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = Color.White,
            )
            Text(
                " / ${com.yanchi.music.ui.format.formatPlayTime(total)}",
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.55f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(22.dp)
                .pointerInput(total, stepMs) {
                    // 同上：按下就张开（点一下也看得见），松手收回；只有真拖过才 seek
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        dragging = true
                        anchorMs = livePos.coerceIn(0L, total)
                        startX = down.position.x
                        dragMs = anchorMs
                        onInteract?.invoke()
                        var moved = false
                        var lifted = false
                        while (!lifted) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                lifted = true
                                break
                            }
                            val dx = change.position.x - startX
                            if (!moved && kotlin.math.abs(dx) > viewConfiguration.touchSlop) moved = true
                            if (moved) {
                                dragMs = snapMs(
                                    anchorMs + scrubDeltaMs(dx, size.width.toFloat(), total),
                                    stepMs, total,
                                )
                                change.consume()
                            }
                            onInteract?.invoke()
                        }
                        dragging = false
                        if (moved) onSeek(dragMs.coerceIn(0L, total))
                    }
                },
        ) {
            val cy = size.height / 2f
            val bar = (3f + 3f * grow).dp.toPx()
            val r = (5f + 3f * grow).dp.toPx()
            if (grow > 0.01f) {
                val haloH = (bar + 14.dp.toPx() * grow)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.10f * grow),
                    topLeft = androidx.compose.ui.geometry.Offset(0f, cy - haloH / 2f),
                    size = androidx.compose.ui.geometry.Size(size.width, haloH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(haloH / 2f),
                )
            }
            // 轨道整条留白一点点，圆点从轨道里露出来
            val left = r
            val usable = (size.width - r * 2).coerceAtLeast(1f)
            drawRoundRect(
                color = Color.White.copy(alpha = 0.22f),
                topLeft = androidx.compose.ui.geometry.Offset(left, cy - bar / 2f),
                size = androidx.compose.ui.geometry.Size(usable, bar),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(bar / 2f),
            )
            drawRoundRect(
                color = Color.White.copy(alpha = 0.92f),
                topLeft = androidx.compose.ui.geometry.Offset(left, cy - bar / 2f),
                size = androidx.compose.ui.geometry.Size(usable * frac, bar),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(bar / 2f),
            )
            if (grow > 0.01f) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.25f * grow),
                    radius = r * 1.9f,
                    center = androidx.compose.ui.geometry.Offset(left + usable * frac, cy),
                )
            }
            drawCircle(
                color = Color.White,
                radius = r,
                center = androidx.compose.ui.geometry.Offset(left + usable * frac, cy),
            )
        }
    }
}

private fun Context.findActivity(): Activity? {
    var c = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * 上/下滑切上一首、下一首。
 *
 * 只在竖向位移明显大于横向、且超过阈值时才认，认了就 consume —— 这样滑块横向拖动、
 * 点按钮都不会被它抢走；用法是贴在"没人会横拖"的区域上（播放页整块背景、音乐页的大封面）。
 */
fun Modifier.verticalSwipeSwitch(
    onSwipeUp: () -> Unit,
    onSwipeDown: () -> Unit,
    threshold: androidx.compose.ui.unit.Dp = 72.dp,
): Modifier = this.pointerInput(onSwipeUp, onSwipeDown, threshold) {
    val px = threshold.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var dy = 0f
        var dx = 0f
        var consumed = false
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            val delta = change.positionChange()
            dy += delta.y
            dx += delta.x
            if (!consumed && kotlin.math.abs(dy) > px && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.6f) {
                consumed = true
            }
            if (consumed) change.consume()
            if (!change.pressed) break
        }
        if (kotlin.math.abs(dy) > px && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.6f) {
            if (dy < 0) onSwipeUp() else onSwipeDown()
        }
    }
}
