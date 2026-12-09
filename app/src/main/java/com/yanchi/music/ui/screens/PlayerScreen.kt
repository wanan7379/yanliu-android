package com.yanchi.music.ui.screens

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
    /** 用户选定的档位；上面的 quality 是实际拿到的档位，两者可能不同 */
    selectedQuality: Quality? = null,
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
    onSelectQuality: (Quality) -> Unit = {},
    repeatMode: Int = 0,
    onCycleRepeatMode: () -> Unit = {},
    /** 队列来自专辑/歌单时的封面：优先显示它，单曲封面退居其次 */
    queueCover: String? = null,
    queueTitle: String? = null,
    /** 一次性提示，比如「没有无损档，已用标准播放」 */
    hint: String? = null,
    modifier: Modifier = Modifier,
) {
    val shownCover: String? = queueCover ?: song.coverUrl
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var showCover by remember(song.id) { mutableStateOf(true) }
    var qualityPicker by remember { mutableStateOf(false) }
    // 拖进度条时，歌词和时钟要跟着手指走；只在抬手才真 seek，
    // 否则进度条在 3:00、歌词还停在 1:20，看起来就是「打架」
    var dragPreview by remember { mutableStateOf<Long?>(null) }
    val shownMs = dragPreview ?: positionMs

    Box(modifier = modifier.fillMaxSize().background(PlayerPalette.Base)) {
        PlayerBackdrop(song, shownCover)

        when {
            landscape -> LandscapePlayer(
                song = song, isPlaying = isPlaying, positionMs = shownMs, durationMs = durationMs,
                lyrics = lyrics, lyricsLoading = lyricsLoading, isFavorite = isFavorite,
                onToggle = onToggle, onNext = onNext, onPrev = onPrev, onSeek = onSeek,
                onPreview = { dragPreview = it },
                previewHintOf = { ms -> lyrics.getOrNull(LrcParser.indexAt(lyrics, ms))?.text },
                onToggleFavorite = onToggleFavorite, onRotate = onRotate,
                cover = shownCover,
            )
            showCover -> CoverPlayer(
                song = song, index = index, total = total, quality = quality,
                isPlaying = isPlaying, positionMs = shownMs, durationMs = durationMs,
                lyrics = lyrics, isFavorite = isFavorite,
                onToggle = onToggle, onNext = onNext, onPrev = onPrev, onSeek = onSeek,
                onPreview = { dragPreview = it },
                previewHintOf = { ms -> lyrics.getOrNull(LrcParser.indexAt(lyrics, ms))?.text },
                onToggleFavorite = onToggleFavorite, onCollapse = onCollapse,
                onShowLyrics = { showCover = false }, onOpenQueue = onOpenQueue,
                onOpenQuality = { qualityPicker = true },
                repeatMode = repeatMode, onCycleRepeatMode = onCycleRepeatMode, cover = shownCover,
            )
            else -> LyricsPlayer(
                song = song, index = index, total = total,
                isPlaying = isPlaying, positionMs = shownMs, durationMs = durationMs,
                lyrics = lyrics, lyricsLoading = lyricsLoading, isFavorite = isFavorite,
                onToggle = onToggle, onNext = onNext, onPrev = onPrev, onSeek = onSeek,
                onPreview = { dragPreview = it },
                previewHintOf = { ms -> lyrics.getOrNull(LrcParser.indexAt(lyrics, ms))?.text },
                onToggleFavorite = onToggleFavorite, onCollapse = onCollapse,
                onShowCover = { showCover = true }, onRotate = onRotate,
                dragging = dragPreview != null, cover = shownCover,
            )
        }

        if (hint != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Text(
                    text = hint,
                    fontSize = 12.sp,
                    color = Palette.Amber,
                    modifier = Modifier
                        .padding(top = 88.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(PlayerPalette.Card.copy(alpha = 0.92f))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }

        if (qualityPicker) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable { qualityPicker = false },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .width(260.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(PlayerPalette.Card)
                        .clickable(enabled = false) {}
                        .padding(vertical = 10.dp),
                ) {
                    Text(
                        text = if (selectedQuality != null && quality != null && selectedQuality != quality) {
                            "音质 · 已选${selectedQuality.label}，实际${quality.label}"
                        } else {
                            "音质 · 实际${quality?.label ?: "未知"}"
                        },
                        fontSize = 12.sp,
                        color = PlayerPalette.TextTertiary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    // 音质菜单要跟「这个源真能做到什么」对齐：不支持的直接置灰不可点，
                    // 需要登录才能拿的高音质在档位后标平台名，别让人点完才发现拿不到
                    val srcId = song.sourceId
                    Quality.fallbackChain.forEach { q ->
                        val supported = com.yanchi.music.core.source.QualityGate.isSupported(srcId, q)
                        val needSpec = com.yanchi.music.core.source.QualityGate.loginSpecNeeded(srcId, q)
                        val isCurrent = q == (selectedQuality ?: quality)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = supported) {
                                    qualityPicker = false
                                    onSelectQuality(q)
                                }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                q.label,
                                fontSize = 15.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = when {
                                    !supported -> PlayerPalette.TextTertiary.copy(alpha = 0.45f)
                                    isCurrent -> Palette.Amber
                                    else -> PlayerPalette.TextPrimary
                                },
                            )
                            if (needSpec != null) {
                                Text(
                                    text = "需登录${needSpec.displayName}",
                                    fontSize = 10.sp,
                                    color = Palette.Amber.copy(alpha = 0.8f),
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            } else if (!supported) {
                                Text(
                                    text = "该源不支持",
                                    fontSize = 10.sp,
                                    color = PlayerPalette.TextTertiary,
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            if (isCurrent) {
                                Icon(
                                    Icons.Rounded.Check,
                                    "当前音质",
                                    tint = Palette.Amber,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerBackdrop(song: Song, cover: String? = null) {
    AsyncImage(
        model = cover ?: song.coverUrl,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alpha = 0.38f,
        modifier = Modifier.fillMaxSize().blur(80.dp),
    )
    Box(
        modifier = Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(
                    // 顶部不再比下面亮一截，整页是同一块渐暗的底，内容和背景才不生硬分块
                    PlayerPalette.BaseTop.copy(alpha = 0.62f),
                    PlayerPalette.Base.copy(alpha = 0.90f),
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
    onPreview: (Long?) -> Unit = {},
    previewHintOf: (Long) -> String? = { null },
    onToggleFavorite: () -> Unit,
    onCollapse: () -> Unit,
    onShowCover: () -> Unit,
    onRotate: () -> Unit,
    dragging: Boolean = false,
    cover: String? = null,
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
            IconButton(onClick = onCollapse, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Rounded.KeyboardArrowDown, "收起", tint = PlayerPalette.TextPrimary, modifier = Modifier.size(26.dp))
            }
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("正在播放", fontSize = 13.sp, color = PlayerPalette.TextPrimary.copy(alpha = 0.86f))
                if (total > 0) {
                    Text("${index + 1} / $total", fontSize = 11.sp, color = PlayerPalette.TextTertiary)
                }
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = PlayerPalette.TextPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }
            IconButton(onClick = onShowCover, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Rounded.Image, "封面", tint = PlayerPalette.TextPrimary.copy(alpha = 0.85f), modifier = Modifier.size(21.dp))
            }
        }

        // 小封面行
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onShowCover,
                )
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = cover ?: song.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1B1B1E)),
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
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "收藏",
                    tint = if (isFavorite) Palette.Amber else PlayerPalette.TextSecondary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                // 点歌词区空白就滑回大封面；不给水波纹，免得像「点了张卡片」
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onShowCover,
                ),
        ) {
            if (lyrics.isNotEmpty()) {
                LyricView(
                    lines = lyrics,
                    positionMs = positionMs,
                    isPlaying = isPlaying,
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                // 拖进度时这一行整块退场：气泡要占轨道正上方，留着它就会把气泡压住
                .graphicsLayer { alpha = if (dragging) 0f else 1f },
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
            onPreview = onPreview,
            previewHintOf = previewHintOf,
            snapMsOf = { t -> snapToLineStart(lyrics, t) },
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
    onPreview: (Long?) -> Unit = {},
    previewHintOf: (Long) -> String? = { null },
    onToggleFavorite: () -> Unit,
    onCollapse: () -> Unit,
    onShowLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenQuality: () -> Unit = {},
    repeatMode: Int = 0,
    onCycleRepeatMode: () -> Unit = {},
    cover: String? = null,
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
                IconButton(onClick = onCollapse, modifier = Modifier.offset(x = (-8).dp).size(44.dp)) {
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
                IconButton(onClick = onShowLyrics, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Rounded.FormatAlignLeft, "歌词", tint = PlayerPalette.TextPrimary.copy(alpha = 0.85f), modifier = Modifier.size(22.dp))
                }
            }

            Spacer(Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(coverSize)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF1B1B1E))
                    .clickable(onClick = onShowLyrics),
            ) {
                AsyncImage(
                    model = cover ?: song.coverUrl,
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
                            .clickable(enabled = song.sourceId != "local", onClick = onOpenQuality)
                            .padding(horizontal = 7.dp, vertical = 3.dp),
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
                IconButton(onClick = onToggleFavorite, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "收藏",
                        tint = if (isFavorite) Palette.Amber else PlayerPalette.TextSecondary,
                        modifier = Modifier.size(24.dp),
                    )
                }
                // 播放模式：顺序 / 单曲循环 / 随机，点一下切一个
                IconButton(onClick = onCycleRepeatMode, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = when (repeatMode) {
                            1 -> Icons.Rounded.RepeatOne
                            2 -> Icons.Rounded.Shuffle
                            else -> Icons.Rounded.Repeat
                        },
                        contentDescription = "播放模式",
                        tint = if (repeatMode == 0) PlayerPalette.TextSecondary else Palette.Amber,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text("${index + 1} / $total", fontSize = 12.sp, color = PlayerPalette.TextTertiary)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onOpenQueue, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Rounded.PlaylistPlay, "播放列表", tint = PlayerPalette.TextSecondary, modifier = Modifier.size(23.dp))
                }
            }

            Spacer(Modifier.weight(1f))

            ProgressBar(
                positionMs = positionMs,
                durationMs = durationMs,
                onSeek = onSeek,
                onPreview = onPreview,
                previewHintOf = previewHintOf,
                snapMsOf = { t -> snapToLineStart(lyrics, t) },
            )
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
    onPreview: (Long?) -> Unit = {},
    previewHintOf: (Long) -> String? = { null },
    onToggleFavorite: () -> Unit,
    onRotate: () -> Unit,
    cover: String? = null,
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
                    model = cover ?: song.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(148.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF1B1B1E)),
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
                    IconButton(onClick = onToggleFavorite, modifier = Modifier.size(44.dp)) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "收藏",
                            tint = if (isFavorite) Palette.Amber else PlayerPalette.TextSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(onClick = onToggle, modifier = Modifier.size(44.dp)) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Palette.Amber,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(Modifier.width(2.dp))
                    IconButton(onClick = onPrev, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.SkipPrevious, "上一首", tint = PlayerPalette.TextSecondary, modifier = Modifier.size(19.dp))
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.SkipNext, "下一首", tint = PlayerPalette.TextSecondary, modifier = Modifier.size(19.dp))
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxHeight().padding(start = 6.dp, end = 24.dp)) {
                if (lyrics.isNotEmpty()) {
                    LyricView(
                        lines = lyrics,
                        positionMs = positionMs,
                        isPlaying = isPlaying,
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
            onPreview = onPreview,
            previewHintOf = previewHintOf,
            snapMsOf = { t -> snapToLineStart(lyrics, t) },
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
            }
        }
    }
}


/**
 * 边缘渐隐：把这一层自己画的内容在上下两侧擦淡，削的是透明度，不是盖一层颜色，
 * 所以底下的封面/渐变怎么变都不会露出一块矩形暗块。
 */
private fun Modifier.edgeFade(top: Dp = 96.dp, bottom: Dp = 96.dp): Modifier = this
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
private fun KaraokeLine(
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
private fun snapToLineStart(lines: List<LyricLine>, t: Long): Long? {
    if (lines.isEmpty()) return null
    val idx = lines.indexOfLast { it.timeMs <= t }
    if (idx < 0) return null
    val start = lines[idx].timeMs
    // 按「这一句在屏幕上停留的时间段」判断，而不是固定秒数阈值：
    // 长句可以停七八秒，用 5 秒硬阈值会把长句里的大半段排除在外，那是假吸附
    val end = lines.getOrNull(idx + 1)?.timeMs ?: (start + 6_000L)
    return if (t < end) start else null
}

@Composable
private fun ProgressBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Float) -> Unit,
    onPreview: (Long?) -> Unit = {},
    previewHintOf: (Long) -> String? = { null },
    /** 抬手时把落点吸到某一句的开头；返回 null 表示这一下不吸附 */
    snapMsOf: (Long) -> Long? = { null },
    modifier: Modifier = Modifier,
) {
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    var dragging by remember { mutableFloatStateOf(-1f) }
    var trackWidth by remember { mutableIntStateOf(0) }
    var bubbleW by remember { mutableIntStateOf(0) }
    val shown = if (dragging >= 0f) dragging else fraction
    val draggingMs = if (dragging >= 0f && durationMs > 0) (dragging * durationMs).toLong() else null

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
