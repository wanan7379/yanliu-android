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
internal fun ProgressBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Float) -> Unit,
    onPreview: (Long?) -> Unit = {},
    previewHintOf: (Long) -> String? = { null },
    /** 抬手时把落点吸到某一句的开头；返回 null 表示这一下不吸附 */
    snapMsOf: (Long) -> Long? = { null },
    /** 直播：没有总时长也没有可拖的进度，只留一个 LIVE 标记 */
    live: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    var dragging by remember { mutableFloatStateOf(-1f) }
    var trackWidth by remember { mutableIntStateOf(0) }
    var bubbleW by remember { mutableIntStateOf(0) }
    val shown = if (dragging >= 0f) dragging else fraction
    val draggingMs = if (dragging >= 0f && durationMs > 0) (dragging * durationMs).toLong() else null

    if (live) {
        Row(
            modifier = modifier.fillMaxWidth().height(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(Palette.Amber))
            Spacer(Modifier.width(6.dp))
            Text("直播", fontSize = 11.sp, color = PlayerPalette.TextSecondary)
            Spacer(Modifier.weight(1f))
            Text("不可拖动", fontSize = 11.sp, color = PlayerPalette.TextTertiary.copy(alpha = 0.6f))
        }
        return
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            // 22dp 太窄，手指稍微偏一点就打空；给到 36dp，轨道本身还是 2dp
            .height(36.dp)
            .onSizeChanged { trackWidth = it.width }
            .pointerInput(durationMs) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (trackWidth <= 0) return@awaitEachGesture
                    // 按下就先在视觉上跟手，真正 seek 只在抬手时做一次；
                    // 以前 tap 与 drag 两个手势识别器并存，抬手时会用「按下的位置」再 seek 一次，
                    // 从左侧起拖就会被打回 0 —— 这就是进度条归零的来由
                    dragging = (down.position.x / trackWidth).coerceIn(0f, 1f)
                    onPreview((dragging * durationMs).toLong())
                    var moved = false
                    var lastX = down.position.x
                    while (true) {
                        val event = awaitPointerEvent()
                        val ch = event.changes.firstOrNull() ?: break
                        lastX = ch.position.x
                        if (!ch.pressed) break
                        if (kotlin.math.abs(ch.position.x - down.position.x) > viewConfiguration.touchSlop) {
                            moved = true
                            dragging = (ch.position.x / trackWidth).coerceIn(0f, 1f)
                            onPreview((dragging * durationMs).toLong())
                        }
                        ch.consume()
                    }
                    val raw = (if (moved) lastX else down.position.x) / trackWidth.coerceAtLeast(1)
                    val rawFraction = raw.coerceIn(0f, 1f)
                    // 汽水那种句首吸附：落点先落到原始位置，再看这个位置归哪一句，
                    // 归得上就把时间对齐到那句开头，一句歌词一指宽，手指精度不够也能落准
                    val rawMs = (rawFraction * durationMs).toLong()
                    val snappedMs = if (durationMs > 0) snapMsOf(rawMs) else null
                    // 留一条日志：拖动落点与吸附结果，线上出问题能直接看出是谁把时间改歪了
                    com.yanchi.music.core.log.YLog.i(
                        "seek",
                        "raw=${rawMs}ms snapped=${snappedMs ?: -1L}ms ${
                            if (snappedMs != null) "吸附到句首 -${rawMs - snappedMs}ms" else "不吸附"
                        }",
                    )
                    onSeek(
                        if (snappedMs != null && durationMs > 0) {
                            (snappedMs.toFloat() / durationMs).coerceIn(0f, 1f)
                        } else {
                            rawFraction
                        }
                    )
                    dragging = -1f
                    onPreview(null)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(PlayerPalette.Hairline),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(shown)
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(Palette.Amber),
        )

        // 拖的时候手指上方浮一小块：上面是目标时间，下面是那一句歌词。
        // 松手才 seek，所以这里看到什么，松手就从哪儿开始 —— 不用凭感觉
        if (draggingMs != null) {
            val hint = previewHintOf(draggingMs)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .onSizeChanged { bubbleW = it.width }
                    .offset {
                        val half = bubbleW / 2f
                        val raw = dragging * trackWidth - half
                        val maxX = (trackWidth - bubbleW).coerceAtLeast(0).toFloat()
                        IntOffset(
                            raw.coerceIn(0f, maxX).roundToInt(),
                            -46.dp.roundToPx(),
                        )
                    }
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF121214).copy(alpha = 0.92f))
                    .padding(horizontal = 13.dp, vertical = 8.dp),
            ) {
                // 一行装完：左边是松手后会落到的时刻，右边是那一刻正在唱的那句
                Text(
                    formatDuration(draggingMs),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                if (!hint.isNullOrBlank()) {
                    Text(" · ", fontSize = 11.sp, color = Color.White.copy(alpha = 0.35f))
                    Text(
                        hint,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = Color(0xFFFFFFFF).copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 200.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun Controls(
    shrink: Boolean,
    isPlaying: Boolean,
    onToggle: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    bottomPadding: Dp,
) {
    val main = if (shrink) 58.dp else 70.dp
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = bottomPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrev, modifier = Modifier.size(52.dp)) {
            Icon(
                Icons.Rounded.SkipPrevious,
                "上一首",
                tint = PlayerPalette.TextPrimary.copy(alpha = 0.86f),
                modifier = Modifier.size(29.dp),
            )
        }
        Spacer(Modifier.width(22.dp))
        Box(
            modifier = Modifier.size(main).clip(CircleShape).background(Palette.Amber),
            contentAlignment = Alignment.Center,
        ) {
            IconButton(onClick = onToggle, modifier = Modifier.size(main)) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = Color(0xFF1A0D00),
                    modifier = Modifier.size(if (shrink) 29.dp else 34.dp),
                )
            }
        }
        Spacer(Modifier.width(22.dp))
        IconButton(onClick = onNext, modifier = Modifier.size(52.dp)) {
            Icon(
                Icons.Rounded.SkipNext,
                "下一首",
                tint = PlayerPalette.TextPrimary.copy(alpha = 0.86f),
                modifier = Modifier.size(29.dp),
            )
        }
    }
}

/** 只有真超过一小时才显示小时位，避免出现 "3:55:04" 这种误导性结果 */
internal fun formatDuration(ms: Long): String {
    if (ms <= 0L || ms > 24L * 60 * 60 * 1000) return "0:00"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** 找真正的 Activity：Compose 的 LocalContext 可能被包一层 */
