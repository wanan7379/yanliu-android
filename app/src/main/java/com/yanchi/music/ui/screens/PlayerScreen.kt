package com.yanchi.music.ui.screens

import android.content.res.Configuration
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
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
import com.yanchi.music.ui.theme.PlayerPalette

/**
 * 沉浸式播放页，版式对齐汽水：
 * 竖屏默认是「歌词页」——顶部小封面行 + 满屏滚动歌词 + 左下「横屏播放」；
 * 右上角图标切到「封面页」——大封面底部压当前/下一行歌词 + 歌名品质 + 进度 + 三键；
 * 横屏是「歌词页」的左封面右大字歌词布局。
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
    isFavorite: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    onRotate: () -> Unit = {},
    onOpenQueue: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var showCover by remember(song.id) { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize().background(PlayerPalette.Base)) {
        PlayerBackdrop(song)

        when {
            landscape -> LandscapePlayer(
                song = song, isPlaying = isPlaying, positionMs = positionMs, durationMs = durationMs,
                lyrics = lyrics, lyricsLoading = lyricsLoading, isFavorite = isFavorite,
                onToggle = onToggle, onNext = onNext, onPrev = onPrev, onSeek = onSeek,
                onToggleFavorite = onToggleFavorite, onRotate = onRotate,
            )
            showCover -> CoverPlayer(
                song = song, index = index, total = total, quality = quality,
                isPlaying = isPlaying, positionMs = positionMs, durationMs = durationMs,
                lyrics = lyrics, isFavorite = isFavorite,
                onToggle = onToggle, onNext = onNext, onPrev = onPrev, onSeek = onSeek,
                onToggleFavorite = onToggleFavorite, onCollapse = onCollapse,
                onShowLyrics = { showCover = false }, onOpenQueue = onOpenQueue,
            )
            else -> LyricsPlayer(
                song = song, index = index, total = total,
                isPlaying = isPlaying, positionMs = positionMs, durationMs = durationMs,
                lyrics = lyrics, lyricsLoading = lyricsLoading, isFavorite = isFavorite,
                onToggle = onToggle, onNext = onNext, onPrev = onPrev, onSeek = onSeek,
                onToggleFavorite = onToggleFavorite, onCollapse = onCollapse,
                onShowCover = { showCover = true }, onRotate = onRotate,
            )
        }
    }
}

@Composable
private fun PlayerBackdrop(song: Song) {
    AsyncImage(
        model = song.coverUrl,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alpha = 0.45f,
        modifier = Modifier.fillMaxSize().blur(80.dp),
    )
    Box(
        modifier = Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(
                    PlayerPalette.BaseTop.copy(alpha = 0.86f),
                    PlayerPalette.Base.copy(alpha = 0.94f),
                    PlayerPalette.Base,
                )
            )
        )
    )
}

/* ---------------- 竖屏：歌词页 ---------------- */

@Composable
private fun LyricsPlayer(
    song: Song,
    index: Int,
    total: Int,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    lyrics: List<LyricLine>,
    lyricsLoading: Boolean,
    isFavorite: Boolean,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Float) -> Unit,
    onToggleFavorite: () -> Unit,
    onCollapse: () -> Unit,
    onShowCover: () -> Unit,
    onRotate: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onCollapse, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Rounded.KeyboardArrowDown, "收起", tint = PlayerPalette.TextPrimary, modifier = Modifier.size(26.dp))
            }
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("正在播放", fontSize = 13.sp, color = PlayerPalette.TextPrimary.copy(alpha = 0.86f))
                if (total > 0) {
                    Text("${index + 1} / $total", fontSize = 11.sp, color = PlayerPalette.TextTertiary)
                }
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(38.dp)) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = PlayerPalette.TextPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }
            IconButton(onClick = onShowCover, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Rounded.Image, "封面", tint = PlayerPalette.TextPrimary.copy(alpha = 0.85f), modifier = Modifier.size(21.dp))
            }
        }

        // 小封面行
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = song.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1A1C26)),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    song.title,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 24.sp,
                    color = PlayerPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    song.artist,
                    fontSize = 13.sp,
                    color = PlayerPalette.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(38.dp)) {
                Icon(
                    imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "收藏",
                    tint = if (isFavorite) Palette.Amber else PlayerPalette.TextSecondary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (lyrics.isNotEmpty()) {
                LyricView(
                    lines = lyrics,
                    positionMs = positionMs,
                    align = TextAlign.Center,
                    activeSize = 26.sp,
                    neighborSize = 17.sp,
                    farSize = 15.sp,
                    activeColor = Color.White,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LyricPlaceholder(lyricsLoading)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.White.copy(alpha = 0.1f))
                    .clickable(onClick = onRotate)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.FormatAlignLeft,
                    contentDescription = null,
                    tint = PlayerPalette.TextPrimary.copy(alpha = 0.8f),
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("横屏播放", fontSize = 12.sp, color = PlayerPalette.TextPrimary.copy(alpha = 0.9f))
            }
            Spacer(Modifier.weight(1f))
            Text(formatDuration(positionMs), fontSize = 11.sp, color = PlayerPalette.TextTertiary)
            Text(" / ${formatDuration(durationMs)}", fontSize = 11.sp, color = PlayerPalette.TextTertiary.copy(alpha = 0.6f))
        }
        Spacer(Modifier.height(6.dp))
        ProgressBar(
            positionMs = positionMs,
            durationMs = durationMs,
            onSeek = onSeek,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Controls(
            shrink = true,
            isPlaying = isPlaying,
            onToggle = onToggle,
            onPrev = onPrev,
            onNext = onNext,
            bottomPadding = 8.dp,
        )
    }
}

/* ---------------- 竖屏：封面页 ---------------- */

@Composable
private fun CoverPlayer(
    song: Song,
    index: Int,
    total: Int,
    quality: Quality?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    lyrics: List<LyricLine>,
    isFavorite: Boolean,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Float) -> Unit,
    onToggleFavorite: () -> Unit,
    onCollapse: () -> Unit,
    onShowLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
    ) {
        val coverSize = minOf(maxWidth - 44.dp, maxHeight * 0.42f)
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCollapse, modifier = Modifier.offset(x = (-8).dp).size(40.dp)) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "收起", tint = PlayerPalette.TextPrimary, modifier = Modifier.size(26.dp))
                }
                Text(
                    text = "正在播放",
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = PlayerPalette.TextPrimary,
                )
                IconButton(onClick = onShowLyrics, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.FormatAlignLeft, "歌词", tint = PlayerPalette.TextPrimary.copy(alpha = 0.85f), modifier = Modifier.size(22.dp))
                }
            }

            Spacer(Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(coverSize)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF1A1C26))
                    .clickable(onClick = onShowLyrics),
            ) {
                AsyncImage(
                    model = song.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (lyrics.isNotEmpty()) {
                    val cur = LrcParser.indexAt(lyrics, positionMs)
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.74f))
                                )
                            )
                            .padding(start = 14.dp, end = 14.dp, top = 40.dp, bottom = 14.dp),
                    ) {
                        if (cur in lyrics.indices) {
                            Text(
                                lyrics[cur].text,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            lyrics.getOrNull(cur + 1)?.let { next ->
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    next.text,
                                    fontSize = 15.sp,
                                    color = Color.White.copy(alpha = 0.6f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.title,
                    modifier = Modifier.weight(1f),
                    fontSize = 26.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Black,
                    color = PlayerPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(10.dp))
                if (quality != null) {
                    Text(
                        text = quality.label,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Palette.Amber,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(Palette.Amber.copy(alpha = 0.14f))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                song.artist,
                fontSize = 14.sp,
                color = PlayerPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onToggleFavorite, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "收藏",
                        tint = if (isFavorite) Palette.Amber else PlayerPalette.TextSecondary,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text("${index + 1} / $total", fontSize = 12.sp, color = PlayerPalette.TextTertiary)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onOpenQueue, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.PlaylistPlay, "播放列表", tint = PlayerPalette.TextSecondary, modifier = Modifier.size(23.dp))
                }
            }

            Spacer(Modifier.weight(1f))

            ProgressBar(positionMs = positionMs, durationMs = durationMs, onSeek = onSeek)
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(formatDuration(positionMs), fontSize = 11.sp, color = PlayerPalette.TextTertiary)
                Text(formatDuration(durationMs), fontSize = 11.sp, color = PlayerPalette.TextTertiary)
            }
            Controls(
                shrink = false,
                isPlaying = isPlaying,
                onToggle = onToggle,
                onPrev = onPrev,
                onNext = onNext,
                bottomPadding = 10.dp,
            )
        }
    }
}

/* ---------------- 横屏：歌词 ---------------- */

@Composable
private fun LandscapePlayer(
    song: Song,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    lyrics: List<LyricLine>,
    lyricsLoading: Boolean,
    isFavorite: Boolean,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Float) -> Unit,
    onToggleFavorite: () -> Unit,
    onRotate: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.FormatAlignLeft,
                contentDescription = null,
                tint = PlayerPalette.TextPrimary.copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("歌词", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = PlayerPalette.TextPrimary)
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(onClick = onRotate)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text("退出横屏", fontSize = 12.sp, color = PlayerPalette.TextPrimary.copy(alpha = 0.92f))
            }
        }

        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .width(230.dp)
                    .fillMaxHeight()
                    .padding(start = 18.dp, top = 6.dp),
            ) {
                AsyncImage(
                    model = song.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(148.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF1A1C26)),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    song.title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = PlayerPalette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    song.artist,
                    fontSize = 12.sp,
                    color = PlayerPalette.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleFavorite, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "收藏",
                            tint = if (isFavorite) Palette.Amber else PlayerPalette.TextSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(onClick = onToggle, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Palette.Amber,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(Modifier.width(2.dp))
                    IconButton(onClick = onPrev, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Rounded.SkipPrevious, "上一首", tint = PlayerPalette.TextSecondary, modifier = Modifier.size(19.dp))
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Rounded.SkipNext, "下一首", tint = PlayerPalette.TextSecondary, modifier = Modifier.size(19.dp))
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxHeight().padding(start = 6.dp, end = 24.dp)) {
                if (lyrics.isNotEmpty()) {
                    LyricView(
                        lines = lyrics,
                        positionMs = positionMs,
                        align = TextAlign.Start,
                        activeSize = 38.sp,
                        neighborSize = 24.sp,
                        farSize = 20.sp,
                        activeColor = Color.White,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    LyricPlaceholder(lyricsLoading)
                }
            }
        }

        ProgressBar(
            positionMs = positionMs,
            durationMs = durationMs,
            onSeek = onSeek,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
        )
    }
}

/* ---------------- 公共组件 ---------------- */

@Composable
private fun LyricPlaceholder(loading: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = if (loading) "歌词加载中…" else "该曲暂无歌词",
            fontSize = 14.sp,
            color = PlayerPalette.TextTertiary,
        )
    }
}

/**
 * 滚动歌词：当前行放大高亮并停在中间，前后行淡出，上下边缘渐变遮罩，不套卡片底色。
 */
@Composable
private fun LyricView(
    lines: List<LyricLine>,
    positionMs: Long,
    align: TextAlign,
    activeSize: TextUnit,
    neighborSize: TextUnit,
    farSize: TextUnit,
    activeColor: Color,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val current = LrcParser.indexAt(lines, positionMs)

    LaunchedEffect(current) {
        if (current >= 0) listState.animateScrollToItem(current)
    }

    BoxWithConstraints(modifier = modifier) {
        val half = maxHeight * 0.4f
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = half, bottom = half),
        ) {
            itemsIndexed(lines) { i, line ->
                val active = i == current
                val near = kotlin.math.abs(i - current) == 1
                Text(
                    text = line.text,
                    fontSize = if (active) activeSize else if (near) neighborSize else farSize,
                    lineHeight = if (active) activeSize * 1.45f else farSize * 1.5f,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    color = when {
                        active -> activeColor
                        near -> activeColor.copy(alpha = 0.55f)
                        else -> activeColor.copy(alpha = 0.26f)
                    },
                    textAlign = align,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = if (active) 12.dp else 8.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(90.dp)
                .background(Brush.verticalGradient(listOf(PlayerPalette.Base.copy(alpha = 0.92f), Color.Transparent))),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(90.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, PlayerPalette.Base.copy(alpha = 0.92f)))),
        )
    }
}

@Composable
private fun ProgressBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    var dragging by remember { mutableFloatStateOf(-1f) }
    var trackWidth by remember { mutableIntStateOf(0) }
    val shown = if (dragging >= 0f) dragging else fraction

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(22.dp)
            .onSizeChanged { trackWidth = it.width }
            .pointerInput(durationMs) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (trackWidth <= 0) return@awaitEachGesture
                    // 按下就先在视觉上跟手，真正 seek 只在抬手时做一次；
                    // 以前 tap 与 drag 两个手势识别器并存，抬手时会用「按下的位置」再 seek 一次，
                    // 从左侧起拖就会被打回 0 —— 这就是进度条归零的来由
                    dragging = (down.position.x / trackWidth).coerceIn(0f, 1f)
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
                        }
                        ch.consume()
                    }
                    if (moved) onSeek((lastX / trackWidth).coerceIn(0f, 1f))
                    else onSeek((down.position.x / trackWidth).coerceIn(0f, 1f))
                    dragging = -1f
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
    }
}

@Composable
private fun Controls(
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
                    tint = Color(0xFF15161C),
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
