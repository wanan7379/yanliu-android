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
internal fun LyricsPlayer(
    ui: PlayerUiModel,
    actions: PlayerActions,
) {
    val song = ui.song
    val index = ui.index
    val total = ui.total
    val isPlaying = ui.isPlaying
    val positionMs = ui.positionMs
    val durationMs = ui.durationMs
    val lyrics = ui.lyrics
    val lyricsLoading = ui.lyricsLoading
    val isFavorite = ui.isFavorite
    val dragging = ui.dragging
    val cover = ui.cover
    val previewHintOf: (Long) -> String? = { ui.previewText(it) }
    val onToggle = actions.toggle
    val onNext = actions.next
    val onPrev = actions.prev
    val onSeek = actions.seek
    val onPreview = actions.preview
    val onToggleFavorite = actions.toggleFavorite
    val onCollapse = actions.collapse
    val onShowCover = actions.showCover
    val onRotate = actions.rotate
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
            // 歌词版式以前没有音质入口：在歌词页想换档只能先点回封面。
            com.yanchi.music.ui.components.QualityChip(
                label = com.yanchi.music.ui.components.qualityChipLabel(ui.quality, ui.selectedQuality),
                onClick = actions.openQuality,
            )
            Spacer(Modifier.width(2.dp))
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
                LyricPlaceholder(lyricsLoading, live = song.extra.startsWith("live:"))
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
            if (song.extra.startsWith("live:")) {
                Text("直播", fontSize = 11.sp, color = PlayerPalette.TextSecondary)
            } else {
                Text(formatDuration(positionMs), fontSize = 11.sp, color = PlayerPalette.TextTertiary)
                Text(" / ${formatDuration(durationMs)}", fontSize = 11.sp, color = PlayerPalette.TextTertiary.copy(alpha = 0.6f))
            }
        }
        Spacer(Modifier.height(6.dp))
        ProgressBar(
            positionMs = positionMs,
            durationMs = durationMs,
            onSeek = onSeek,
            onPreview = onPreview,
            previewHintOf = previewHintOf,
            snapMsOf = { t -> snapToLineStart(lyrics, t) },
            live = song.extra.startsWith("live:"),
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

