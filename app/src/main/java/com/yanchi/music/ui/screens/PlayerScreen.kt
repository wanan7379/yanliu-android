package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.theme.Palette

@Composable
fun PlayerScreen(
    song: Song,
    quality: Quality?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onToggle: () -> Unit,
    onSeek: (Float) -> Unit,
    onCollapse: () -> Unit,
) {
    val bg = Brush.verticalGradient(
        listOf(
            Palette.Ink,
            Palette.InkElevated,
            Palette.Amber.copy(alpha = 0.10f),
            Palette.Ink,
        )
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCollapse) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "收起",
                        tint = Palette.TextMain,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "正在播放",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextSub,
                )
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.size(48.dp))
            }

            Spacer(Modifier.height(24.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(Palette.InkCard),
            ) {
                AsyncImage(
                    model = song.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Spacer(Modifier.height(28.dp))

            Text(
                text = song.title,
                style = MaterialTheme.typography.headlineMedium,
                color = Palette.TextMain,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Palette.TextSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (quality != null) {
                    Spacer(Modifier.size(10.dp))
                    Text(
                        text = quality.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.Amber,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Palette.Amber.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            var dragging by remember { mutableFloatStateOf(-1f) }
            val fraction = when {
                dragging >= 0f -> dragging
                durationMs > 0 -> (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
                else -> 0f
            }
            Slider(
                value = fraction,
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    if (dragging >= 0f) onSeek(dragging)
                    dragging = -1f
                },
                colors = SliderDefaults.colors(
                    thumbColor = Palette.Amber,
                    activeTrackColor = Palette.Amber,
                    inactiveTrackColor = Palette.TextSub.copy(alpha = 0.25f),
                ),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatMs((durationMs * fraction).toLong()), style = MaterialTheme.typography.labelSmall, color = Palette.TextSub)
                Text(formatMs(durationMs), style = MaterialTheme.typography.labelSmall, color = Palette.TextSub)
            }

            Spacer(Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onToggle,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Palette.Amber),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Palette.Ink,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

private fun formatMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
