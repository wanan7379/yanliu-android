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
internal fun LandscapePlayer(
    ui: PlayerUiModel,
    actions: PlayerActions,
) {
    val song = ui.song
    val isPlaying = ui.isPlaying
    val positionMs = ui.positionMs
    val durationMs = ui.durationMs
    val lyrics = ui.lyrics
    val lyricsLoading = ui.lyricsLoading
    val isFavorite = ui.isFavorite
    val cover = ui.cover
    val previewHintOf: (Long) -> String? = { ui.previewText(it) }
    val onToggle = actions.toggle
    val onNext = actions.next
    val onPrev = actions.prev
    val onSeek = actions.seek
    val onPreview = actions.preview
    val onToggleFavorite = actions.toggleFavorite
    val onRotate = actions.rotate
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
                    // 横屏以前也没有音质入口
                    com.yanchi.music.ui.components.QualityChip(
                        label = com.yanchi.music.ui.components.qualityChipLabel(ui.quality, ui.selectedQuality),
                        onClick = actions.openQuality,
                    )
                    Spacer(Modifier.width(6.dp))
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
                    LyricPlaceholder(lyricsLoading, live = song.extra.startsWith("live:"))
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
            live = song.extra.startsWith("live:"),
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
        )
    }
}

/* ---------------- 公共组件 ---------------- */

