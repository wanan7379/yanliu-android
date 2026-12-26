package com.yanchi.music.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.components.SongRow

/**
 * 专辑页 / 歌单页共用的「作品集」页面，版式对齐汽水：
 * 顶部大封面 + 背后两层斜置重影框，往下是大字标题、演唱者、简介、
 * 参数条、两个大按钮（播放全部 / 随机播放），再往下是带序号曲目列表。
 *
 * 之前歌单页是「标题 + 一列卡片」，专辑页原本打算再走一遍搜索，两者都不对；
 * 现在合成同一个页面，数据由调用方给，页面只负责编排。
 */
@Composable
fun CollectionScreen(
    headerLabel: String,
    title: String,
    subtitle: String,
    coverUrl: String?,
    description: String?,
    note: String?,
    songs: List<Song>,
    currentKey: String?,
    isFavorite: (Song) -> Boolean,
    onPlay: (Song) -> Unit,
    onPlayAll: () -> Unit,
    onShuffleAll: () -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onBack: () -> Unit,
    loading: Boolean = false,
    /** 空列表时的说明；专辑和歌单不是同一句话 */
    emptyText: String = "这张专辑没拿到曲目",
    /** 给了就从这份列表起播（队列=整张），不给就退回单曲播放 */
    onPlayFrom: ((List<Song>, Song) -> Unit)? = null,
) {
    val bg = MaterialTheme.colorScheme.background
    val accent = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surface
    val variant = MaterialTheme.colorScheme.surfaceVariant
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // 「更多」不再是死按钮：播放全部 / 随机播放 / 一次收藏没收藏过的
    var moreOpen by remember { mutableStateOf(false) }

    // 页面入场：轻触反馈 + 从 0.94 推近到 1，同时淡入。
    // B13 的第三件（打开歌单/专辑的转场）一直没做——以前是从列表直接「切」过去，没有任何过渡。
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        entered = true
    }
    val enterScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.94f,
        animationSpec = tween(240),
        label = "collectionScale",
    )
    val enterAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(200),
        label = "collectionAlpha",
    )
    val enterMod = Modifier.graphicsLayer {
        scaleX = enterScale
        scaleY = enterScale
        alpha = enterAlpha
    }

    // 横屏：歌单/专辑改成 Coda 式的封面流（带倒影、随距离倾斜），一屏能横着翻
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    if (landscape && songs.isNotEmpty()) {
        // 整页一个 Box 兜住，返回钮和标题才不会被外层布局摆到屏幕中间
        Box(
            Modifier
                .fillMaxSize()
                .background(bg)
                .then(enterMod),
        ) {
            com.yanchi.music.ui.components.CoverFlowRow(
                songs = songs,
                currentKey = currentKey,
                onClick = { song -> (onPlayFrom ?: { _, s -> onPlay(s) })(songs, song) },
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(top = 50.dp, bottom = 6.dp),
            )
            // 左上角留一个返回：横屏没有列表可下滑，别让人退不出去
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 12.dp, top = 6.dp)
                    .size(40.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(variant.copy(alpha = 0.7f))
                    .clickable { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ArrowBack,
                    "返回",
                    tint = onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = onSurface,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 62.dp, top = 14.dp, end = 200.dp),
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .then(enterMod),
        contentPadding = PaddingValues(bottom = 96.dp),
    ) {
        // ── 顶部封面区（含返回与更多） ─────────────────────────────
        item(key = "__cover") {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(352.dp),
                contentAlignment = Alignment.Center,
            ) {
                // 背后两层斜置的重影框，模拟汽水封面下的唱片/光晕
                Box(
                    Modifier
                        .size(232.dp)
                        .graphicsLayer {
                            rotationZ = -9f
                            translationX = -16f
                            translationY = 10f
                            alpha = 0.16f
                        }
                        .clip(RoundedCornerShape(26.dp))
                        .background(onSurface.copy(alpha = 0.35f)),
                )
                Box(
                    Modifier
                        .size(232.dp)
                        .graphicsLayer {
                            rotationZ = 7f
                            translationX = 18f
                            translationY = 4f
                            alpha = 0.12f
                        }
                        .clip(RoundedCornerShape(26.dp))
                        .background(onSurface.copy(alpha = 0.3f)),
                )
                Box(
                    Modifier
                        .size(210.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(variant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (coverUrl != null) {
                        AsyncImage(
                            model = coverUrl,
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            title.take(1),
                            fontSize = 54.sp,
                            fontWeight = FontWeight.Black,
                            color = muted,
                        )
                    }
                }
                // 底部渐隐，让封面自然过渡到正文
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(bg.copy(alpha = 0f), bg.copy(alpha = 0.85f), bg),
                            ),
                        ),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(start = 6.dp, end = 10.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            "返回",
                            tint = onSurface,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        headerLabel,
                        fontSize = 12.sp,
                        color = muted,
                    )
                    Box {
                        IconButton(onClick = { moreOpen = true }, modifier = Modifier.size(44.dp)) {
                            Icon(
                                Icons.Rounded.MoreHoriz,
                                "更多",
                                tint = onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("播放全部", fontSize = 14.sp) },
                                onClick = { moreOpen = false; onPlayAll() },
                            )
                            DropdownMenuItem(
                                text = { Text("随机播放", fontSize = 14.sp) },
                                onClick = { moreOpen = false; onShuffleAll() },
                            )
                            if (songs.any { !isFavorite(it) }) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "收藏全部（${songs.count { !isFavorite(it) }} 首）",
                                            fontSize = 14.sp,
                                        )
                                    },
                                    onClick = {
                                        moreOpen = false
                                        songs.filterNot { isFavorite(it) }.forEach(onToggleFavorite)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── 标题 / 演唱者 / 简介 ─────────────────────────────────
        item(key = "__title") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                Text(
                    title,
                    fontSize = 22.sp,
                    lineHeight = 29.sp,
                    fontWeight = FontWeight.Black,
                    color = onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(variant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (coverUrl != null) {
                            AsyncImage(
                                model = coverUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Text(subtitle.take(1), fontSize = 12.sp, color = muted)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        subtitle.ifBlank { "未知来源" },
                        fontSize = 13.5.sp,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!description.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            description,
                            fontSize = 13.sp,
                            color = muted.copy(alpha = 0.9f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text("›", fontSize = 16.sp, color = muted)
                    }
                }
                if (!note.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        note,
                        fontSize = 12.sp,
                        color = accent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(accent.copy(alpha = 0.1f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }

        // ── 参数条 + 收藏/曲目数 ─────────────────────────────────
        item(key = "__stats") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    buildString {
                        append("共 ${songs.size} 首")
                        if (headerLabel.isNotBlank()) append(" · $headerLabel")
                    },
                    fontSize = 12.sp,
                    color = muted,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.Rounded.Favorite,
                    null,
                    tint = muted,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    " ${songs.count { isFavorite(it) }}",
                    fontSize = 12.sp,
                    color = muted,
                )
            }
        }

        // ── 播放全部 / 随机播放 ─────────────────────────────────
        item(key = "__actions") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(accent)
                        .clickable(enabled = songs.isNotEmpty(), onClick = onPlayAll)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "播放全部 ${songs.size}",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Row(
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(variant)
                        .clickable(enabled = songs.isNotEmpty(), onClick = onShuffleAll)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Rounded.Shuffle,
                        null,
                        tint = onSurface,
                        modifier = Modifier.size(19.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "随机播放",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = onSurface,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (loading) {
            item(key = "__loading") {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = accent, modifier = Modifier.size(26.dp))
                }
            }
        } else if (songs.isEmpty()) {
            item(key = "__empty") {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        emptyText,
                        fontSize = 13.sp,
                        color = muted,
                    )
                }
            }
        }

        // ── 曲目列表：序号 + 封面 + 下首/收藏/更多 ────────────────
        itemsIndexed(songs, key = { _, s -> s.sourceId + ":" + s.id }) { index, song ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(surface.copy(alpha = 0.6f))
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    (index + 1).toString(),
                    fontSize = 11.5.sp,
                    color = muted,
                    modifier = Modifier.width(26.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                SongRow(
                    song = song,
                    isCurrent = currentKey != null && currentKey == song.sourceId + "|" + song.id,
                    isResolving = false,
                    onClick = { onPlayFrom?.invoke(songs, song) ?: onPlay(song) },
                    isFavorite = isFavorite(song),
                    onToggleFavorite = { onToggleFavorite(song) },
                    showCover = false,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
