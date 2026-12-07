package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.core.lyrics.LrcParser
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.theme.Palette
import com.yanchi.music.ui.theme.PlayerPalette

/**
 * 沉浸式播放页。版式对齐汽水音乐：封面做背景虚化、大封面居中、信息左对齐、控制在底部。
 * 上下滑动切歌（上滑下一首、下滑上一首）。
 */
@Composable
fun PlayerScreen(
    song: Song,
    index: Int,
    total: Int,
    quality: Quality?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Float) -> Unit,
    onCollapse: () -> Unit,
    lyrics: List<LyricLine> = emptyList(),
    lyricsLoading: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val swipeThreshold = with(LocalDensity.current) { 90.dp.toPx() }
    var dragAccum by remember(song.id) { mutableFloatStateOf(0f) }
    var showLyrics by remember(song.id) { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(PlayerPalette.Base)
            .pointerInput(song.id) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dragAccum <= -swipeThreshold) onNext()
                        else if (dragAccum >= swipeThreshold) onPrev()
                        dragAccum = 0f
                    },
                    onDragCancel = { dragAccum = 0f },
                    onVerticalDrag = { _, dy -> dragAccum += dy },
                )
            },
    ) {
        val coverSize = minOf(maxWidth - 56.dp, maxHeight * 0.42f)

        // 背景：封面虚化 + 深色压暗，保证文字始终可读
        AsyncImage(
            model = song.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.5f,
            modifier = Modifier.fillMaxSize().blur(64.dp),
        )
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(
                        PlayerPalette.BaseTop.copy(alpha = 0.78f),
                        PlayerPalette.Base.copy(alpha = 0.94f),
                        PlayerPalette.Base,
                    )
                )
            )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCollapse, modifier = Modifier.offset(-8.dp, 0.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "收起",
                        tint = PlayerPalette.TextPrimary,
                    )
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "正在播放",
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = PlayerPalette.TextSecondary,
                    )
                    if (total > 0) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${index + 1} / $total",
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = PlayerPalette.TextTertiary,
                        )
                    }
                }
                Spacer(Modifier.size(40.dp))
            }

            Spacer(Modifier.weight(1f))

            // 大封面 / 歌词，点一下互相切换（有歌词才可切）
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .fillMaxWidth()
                    .height(coverSize)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xFF1A1C26))
                    .pointerInput(song.id) {
                        detectTapGestures(onTap = { if (!lyricsLoading) showLyrics = !showLyrics })
                    },
            ) {
                if (showLyrics) {
                    if (lyrics.isNotEmpty()) {
                        LyricsPanel(
                            lines = lyrics,
                            positionMs = positionMs,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                        )
                    } else {
                        androidx.compose.foundation.layout.Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (lyricsLoading) "歌词加载中…" else "该曲暂无歌词",
                                style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                                color = PlayerPalette.TextTertiary,
                            )
                        }
                    }
                } else {
                    AsyncImage(
                        model = song.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Spacer(Modifier.height(26.dp))

            // 信息区，左对齐（汽水是左对齐而不是居中）
            Text(
                text = song.title,
                style = androidx.compose.material3.MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Black,
                    lineHeight = 34.sp,
                ),
                color = PlayerPalette.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.artist,
                    style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                    color = PlayerPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (quality != null) {
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = quality.label,
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = Palette.Amber,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Palette.Amber.copy(alpha = 0.16f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = when {
                    lyricsLoading -> "歌词加载中…"
                    showLyrics -> "点封面回到封面"
                    else -> "点封面看歌词"
                },
                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                color = PlayerPalette.TextTertiary,
            )

            Spacer(Modifier.weight(1f))

            // 进度 + 时间
            val fraction = if (durationMs > 0) {
                (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            } else 0f
            var dragging by remember { mutableFloatStateOf(-1f) }
            var trackWidth by remember { mutableIntStateOf(0) }
            val shown = if (dragging >= 0f) dragging else fraction

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .onSizeChanged { trackWidth = it.width }
                    .pointerInput(durationMs) {
                        detectTapGestures { offset: Offset ->
                            if (trackWidth > 0) onSeek((offset.x / trackWidth).coerceIn(0f, 1f))
                        }
                    }
                    .pointerInput(durationMs) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                if (trackWidth > 0) dragging = (offset.x / trackWidth).coerceIn(0f, 1f)
                            },
                            onDragEnd = {
                                if (dragging >= 0f) onSeek(dragging)
                                dragging = -1f
                            },
                            onDragCancel = { dragging = -1f },
                            onHorizontalDrag = { change, _ ->
                                if (trackWidth > 0) {
                                    dragging = (change.position.x / trackWidth).coerceIn(0f, 1f)
                                }
                            },
                        )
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
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .offset(x = 5.dp)
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(Palette.Amber),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatDuration((durationMs * shown).toLong()),
                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                    color = PlayerPalette.TextTertiary,
                )
                Text(
                    text = formatDuration(durationMs),
                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                    color = PlayerPalette.TextTertiary,
                )
            }

            Spacer(Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onPrev,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "上一首",
                        tint = PlayerPalette.TextSecondary,
                        modifier = Modifier.size(32.dp),
                    )
                }
                Spacer(Modifier.size(20.dp))
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(Palette.Amber),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(onClick = onToggle, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "暂停" else "播放",
                            tint = Color(0xFF15161C),
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
                Spacer(Modifier.size(20.dp))
                IconButton(
                    onClick = onNext,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一首",
                        tint = PlayerPalette.TextSecondary,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
        }
    }
}

/** 歌词面板：当前行琥珀色加粗，其余暗色，随播放位置自动滚动 */
@Composable
private fun LyricsPanel(
    lines: List<LyricLine>,
    positionMs: Long,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val current = LrcParser.indexAt(lines, positionMs)
    LaunchedEffect(current) {
        if (current >= 0) listState.animateScrollToItem((current - 2).coerceAtLeast(0))
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 40.dp),
    ) {
        itemsIndexed(lines) { i, line ->
            val active = i == current
            Text(
                text = line.text,
                fontSize = if (active) 17.sp else 14.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                color = if (active) Palette.Amber else PlayerPalette.TextTertiary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 7.dp),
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
