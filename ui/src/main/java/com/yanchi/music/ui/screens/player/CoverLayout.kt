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
internal fun CoverPlayer(
    ui: PlayerUiModel,
    actions: PlayerActions,
) {
    // 版式只编排摆放：数据一律从 ui 取、动作一律从 actions 取。
    // 下面这组局部名字是给排版代码用的短名，不是旧签名残留；加字段只改 PlayerUiModel 一处。
    val song = ui.song
    val index = ui.index
    val total = ui.total
    val quality = ui.quality
    val isPlaying = ui.isPlaying
    val positionMs = ui.positionMs
    val durationMs = ui.durationMs
    val lyrics = ui.lyrics
    val isFavorite = ui.isFavorite
    val repeatMode = ui.repeatMode
    val cover = ui.cover
    val previewHintOf: (Long) -> String? = { ui.previewText(it) }
    val onToggle = actions.toggle
    val onNext = actions.next
    val onPrev = actions.prev
    val onSeek = actions.seek
    val onPreview = actions.preview
    val onToggleFavorite = actions.toggleFavorite
    val onCollapse = actions.collapse
    val onShowLyrics = actions.showLyrics
    val onOpenQueue = actions.openQueue
    val onOpenQuality = actions.openQuality
    val onCycleRepeatMode = actions.cycleRepeat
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
                Spacer(Modifier.width(8.dp))
                Text(
                    text = com.yanchi.music.ui.sourceLabel(song.sourceId),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = PlayerPalette.TextSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
                Spacer(Modifier.width(6.dp))
                if (song.extra.startsWith("live:")) {
                    Text(
                        text = "直播",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Palette.Amber,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(Palette.Amber.copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                } else if (quality != null) {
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
                live = song.extra.startsWith("live:"),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (song.extra.startsWith("live:")) {
                    Text("直播", fontSize = 11.sp, color = PlayerPalette.TextSecondary)
                    Text("LIVE", fontSize = 11.sp, color = Palette.Amber)
                } else {
                    Text(formatDuration(positionMs), fontSize = 11.sp, color = PlayerPalette.TextTertiary)
                    Text(formatDuration(durationMs), fontSize = 11.sp, color = PlayerPalette.TextTertiary)
                }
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

