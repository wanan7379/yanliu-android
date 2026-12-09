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
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.theme.Palette

/**
 * 我的页，对齐汽水「我的」：封面拼贴头图 + 圆形头像 + 昵称与统计
 * + 三宫格快捷区 + 一张「源」卡 + 歌单列表。
 * 统计全部来自本机真实数据（播放历史、收藏、已接入源），不编数字。
 */
@Composable
fun MineScreen(
    history: List<Song>,
    onPlay: (Song) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenRecent: () -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenSettings: () -> Unit,
    darkTheme: Boolean = true,
) {
    val context = LocalContext.current
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "-"
    }
    val favoriteCount = remember(history.size) { Favorites.count() }
    // 只要元数据里有定长的曲目就能估出累计时长，估不出来就不显示，不硬凑
    val totalMinutes = remember(history) {
        history.sumOf { it.durationMs }.takeIf { it > 0 }?.let { (it / 60_000).toInt() }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 设置固定在右上角：头图是拼贴图，白字压着，所以按钮用半透明白底而不是实体卡
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                // 头图与滚动内容都画在它之后，不抬一层这颗齿轮会被盖住
                .zIndex(1f),
            contentAlignment = Alignment.TopEnd,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "设置",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        // 头图：播放过的封面拼成 3 列铺满，再压一层暗渐变
        Column(modifier = Modifier.fillMaxWidth()) {
            val cells = history.mapNotNull { it.coverUrl }.take(9)
            for (row in 0 until 3) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    for (col in 0 until 3) {
                        val url = cells.getOrNull(row * 3 + col)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(94.dp)
                                .background(
                                    Brush.linearGradient(
                                        listOf(Color(0xFF231414), Color(0xFF33201A))
                                    )
                                ),
                        ) {
                            if (!url.isNullOrBlank()) {
                                AsyncImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    // 拼贴只当隐约色块用，糊掉才不会把上面的文字吃掉
                                    modifier = Modifier.fillMaxSize().blur(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(400.dp)
                .background(
                    // 遮罩要跟着主题走：深色靠死黑压住拼贴图；浅色若还用死黑，
                    // 就会在暖白页身上方切出一道硬边，所以浅色是「暗 → 暖白」长过渡
                    if (darkTheme) Brush.verticalGradient(
                        0.0f to Color(0xFF050506).copy(alpha = 0.84f),
                        0.45f to Color(0xFF050506).copy(alpha = 0.93f),
                        0.78f to Color(0xFF050506).copy(alpha = 0.97f),
                        1.0f to MaterialTheme.colorScheme.background,
                    ) else Brush.verticalGradient(
                        0.0f to Color(0xFF1B1512).copy(alpha = 0.82f),
                        0.28f to Color(0xFF1B1512).copy(alpha = 0.70f),
                        0.58f to MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                        0.86f to MaterialTheme.colorScheme.background.copy(alpha = 0.96f),
                        1.0f to MaterialTheme.colorScheme.background,
                    )
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(bottom = 92.dp)
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(12.dp))

            Text(
                text = if (totalMinutes != null) "听歌总时长" else "本地播放",
                fontSize = 13.sp,
                color = Color(0xFFFFFFFF).copy(alpha = 0.78f),
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = if (totalMinutes != null) "${totalMinutes / 60}" else "${history.size}",
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (totalMinutes != null) "小时 ${totalMinutes % 60} 分钟" else "首播放过",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFFFFFFF).copy(alpha = 0.85f),
                    modifier = Modifier.padding(bottom = 7.dp),
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Palette.Amber),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("砚", fontSize = 22.sp, fontWeight = FontWeight.Black, color = Palette.Ink)
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "本地模式",
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "未登录",
                            fontSize = 10.sp,
                            color = Color(0xFFFFFFFF).copy(alpha = 0.9f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.White.copy(alpha = 0.14f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "播放记录与收藏只存在这台设备",
                        fontSize = 11.sp,
                        color = Color(0xFFFFFFFF).copy(alpha = 0.62f),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                MiniStat("${history.size}", "播放", Color.White, Color(0xFFFFFFFF).copy(alpha = 0.62f))
                MiniStat("$favoriteCount", "收藏", Color.White, Color(0xFFFFFFFF).copy(alpha = 0.62f))
                MiniStat("${SourceRegistry.online().size}", "音源", Color.White, Color(0xFFFFFFFF).copy(alpha = 0.62f))
            }

            Spacer(Modifier.height(16.dp))

            Spacer(Modifier.height(18.dp))

            Text(
                text = "歌单",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(12.dp))

            PlaylistCard(
                title = "我喜欢的音乐",
                count = "${favoriteCount} 首",
                colors = listOf(Color(0xFF3A1B10), Color(0xFF22140E)),
                onClick = onOpenFavorites,
            )
            Spacer(Modifier.height(10.dp))
            PlaylistCard(
                title = "最近播放",
                count = "${history.size} 首",
                colors = listOf(Color(0xFF1E1E22), Color(0xFF161618)),
                onClick = onOpenRecent,
            )

            Spacer(Modifier.height(16.dp))

            Text(
                text = "最近听过",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            if (history.isEmpty()) {
                Text(
                    text = "还没有听过歌，去发现页搜一首。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surface),
                ) {
                    history.take(4).forEachIndexed { index, song ->
                        if (index > 0) Hairline()
                        HistorySongRow(song = song) { onPlay(song) }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                text = "砚听 ${versionName.substringBefore('-')} · 曲库来自网易云、酷我、咪咕等 ${SourceRegistry.online().size} 个源，直链实时解析。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.42f),
            )

        }
    }

}

private fun onOpenDiscoveryOrPlay(song: Song?, onPlay: (Song) -> Unit, onOpenDiscover: () -> Unit): () -> Unit =
    if (song != null) ({ onPlay(song) }) else onOpenDiscover

@Composable
private fun MiniStat(value: String, label: String, valueColor: Color, labelColor: Color) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = value,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = labelColor,
            modifier = Modifier.padding(bottom = 1.dp),
        )
    }
}

@Composable
private fun PlaylistCard(
    title: String,
    count: String,
    colors: List<Color>,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Brush.linearGradient(colors)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(26.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = count,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Hairline() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(1.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
    )
}

@Composable
private fun HistorySongRow(song: Song, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.MusicNote, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(20.dp),
            )
            AsyncImage(
                model = song.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)),
            )
        }
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = song.artist,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = song.durationLabel,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}
