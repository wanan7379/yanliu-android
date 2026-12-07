package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.theme.Palette

/**
 * 我的页：上半部分是封面铺底的深色沉浸头，下半部分是浅色卡片。
 * 层级照汽水「我的」来：头像、统计、功能列表、最近听过。
 */
@Composable
fun MineScreen(
    history: List<Song>,
    onPlay: (Song) -> Unit,
    onOpenSources: () -> Unit,
    onOpenDiscover: () -> Unit,
    onClearHistory: () -> Unit,
) {
    val context = LocalContext.current
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "-"
    }
    var confirmClear by remember { mutableStateOf(false) }
    val hero = history.firstOrNull()

    Box(modifier = Modifier.fillMaxSize().background(Palette.Ink)) {
        // 头图：最近听的那首封面铺满并压暗，文字才压得住
        if (!hero?.coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = hero?.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.9f,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .blur(38.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(470.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Black.copy(alpha = 0.45f),
                            Color.Black.copy(alpha = 0.75f),
                            Palette.Ink,
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "我的",
                    style = MaterialTheme.typography.displaySmall,
                    color = Palette.TextMain,
                )
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "设置（未实现）",
                        tint = Palette.TextMain.copy(alpha = 0.8f),
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(Palette.Amber),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("砚", fontSize = 24.sp, fontWeight = FontWeight.Black, color = Palette.Ink)
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        text = "本地模式",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = Palette.TextMain,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "未登录 · 播放记录只存在这台设备",
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.TextMain.copy(alpha = 0.62f),
                    )
                }
            }

            Spacer(Modifier.height(22.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                HeroStat("${history.size}", "最近播放")
                HeroStat("${SourceRegistry.all().size}", "已接入源")
                HeroStat(versionName.substringBefore('-'), "版本")
            }

            Spacer(Modifier.height(26.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(vertical = 6.dp),
            ) {
                CardRow("最近播放", if (history.isEmpty()) "暂无" else "${history.size} 首", onOpenDiscover)
                Hairline()
                CardRow("音源", "${SourceRegistry.all().size} 个已接入", onOpenSources)
                Hairline()
                CardRow("清空播放历史", if (history.isEmpty()) "" else "仅本机") { confirmClear = true }
                Hairline()
                CardRow("版本", versionName) { }
            }

            Spacer(Modifier.height(20.dp))

            Text(
                text = "最近听过",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = Palette.TextMain,
            )
            Spacer(Modifier.height(10.dp))

            if (history.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable(onClick = onOpenDiscover)
                        .padding(horizontal = 18.dp, vertical = 22.dp),
                ) {
                    Column {
                        Text(
                            text = "还没有听过歌",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "去发现页搜一首，这里会留下痕迹",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surface),
                ) {
                    history.take(5).forEachIndexed { index, song ->
                        if (index > 0) Hairline()
                        HistorySongRow(song = song) { onPlay(song) }
                    }
                }
            }

            Spacer(Modifier.height(28.dp))
            Text(
                text = "曲库来自网易云、酷我与咪咕，直链实时解析，不做缓存兜底；拿不到就明说不可用。",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextMain.copy(alpha = 0.5f),
            )
            Spacer(Modifier.height(90.dp))
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空播放历史？") },
            text = { Text("只清掉本机的播放记录，不影响搜索和队列。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearHistory()
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun HeroStat(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            fontSize = 26.sp,
            fontWeight = FontWeight.Black,
            color = Palette.TextMain,
            maxLines = 1,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextMain.copy(alpha = 0.55f),
        )
    }
}

@Composable
private fun Hairline() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(1.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
    )
}

@Composable
private fun CardRow(label: String, trailing: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = trailing,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HistorySongRow(song: Song, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = song.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = song.durationLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
        )
    }
}
