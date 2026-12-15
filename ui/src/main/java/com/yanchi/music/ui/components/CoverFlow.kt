package com.yanchi.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.theme.Palette

/**
 * 横屏「封面流」，对齐 Coda 的 Cover Flow：
 * 一排带倒影的封面，视线中心那张正对、两侧按距离倾斜（rotationY）并缩小，
 * 滑到哪张停下（snap），点一下就从这首起播。
 *
 * 只在横屏的歌单/专辑页用；竖屏还是正常的列表——封面流在竖屏里一屏放不下几张，
 * 翻起来还不如列表快。
 */
@Composable
fun CoverFlowRow(
    songs: List<Song>,
    currentKey: String?,
    onClick: (Song) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    // 卡片宽跟着屏幕走：横屏 960dp 宽时约 210dp，一屏能看见 3.5 张，两侧各露半张
    // 横屏的可用高度只有 540 上下，卡片宽要同时受高度约束，否则封面+倒影+文字会顶出屏幕
    val cardW = with(density) {
        val w = configuration.screenWidthDp * 0.30f
        val h = configuration.screenHeightDp * 0.44f
        minOf(w, h).dp
    }
    val coverSize = cardW
    val viewport = with(density) { configuration.screenWidthDp.dp.toPx() }
    // 左右各留半张卡的空位，第一张/最后一张也能停在正中
    val cardPx = with(density) { cardW.toPx() }
    val sidePad = with(density) { (viewport / 2f - cardPx / 2f).toDp() }

    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = sidePad),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        flingBehavior = androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(listState),
    ) {
        itemsIndexedSongs(songs) { index, song ->
            // 读 listState.layoutInfo 会在滑动时触发重组，正好拿来算每张卡离屏幕中心多远
            val layout = listState.layoutInfo
            val center = layout.visibleItemsInfo
                .firstOrNull { it.index == index }
                ?.let { it.offset + it.size / 2f }
            val dist = center?.let { (it - viewport / 2f) / (cardPx * 1.6f) } ?: 0f
            val clamped = dist.coerceIn(-1.4f, 1.4f)
            val isCurrent = currentKey == song.sourceId + "|" + song.id

            Column(
                modifier = Modifier
                    .width(cardW)
                    .graphicsLayer {
                        rotationY = clamped * 32f
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0.5f)
                        val s = (1f - kotlin.math.abs(clamped) * 0.22f).coerceAtLeast(0.72f)
                        scaleX = s
                        scaleY = s
                        alpha = (1f - kotlin.math.abs(clamped) * 0.28f).coerceAtLeast(0.55f)
                        cameraDistance = 12f * density.density
                    }
                    .clickable { onClick(song) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 封面本体
                Box(
                    Modifier
                        .size(coverSize)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1A1A1C)),
                ) {
                    AsyncImage(
                        model = song.coverUrl,
                        contentDescription = song.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (isCurrent) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(Palette.Amber.copy(alpha = 0.10f)),
                        )
                    }
                }
                // 倒影：同一张图上下翻转 + 渐隐，高度压到 38%，像玻璃台面上的影子
                Box(
                    Modifier
                        .height(coverSize * 0.38f)
                        .width(coverSize),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(coverSize * 0.38f)
                            .graphicsLayer {
                                scaleY = -1f
                                alpha = 0.34f
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                            },
                    ) {
                        AsyncImage(
                            model = song.coverUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.0f), Color.Black.copy(alpha = 0.72f)),
                                )
                            ),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    song.title,
                    fontSize = 12.sp,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    color = if (isCurrent) Palette.Amber else Color.White.copy(alpha = 0.86f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    song.artist,
                    fontSize = 10.sp,
                    color = Color.White.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** LazyRow 的 items + 下标，单独抽出来只为了让上面的 lambda 短一点 */
private fun androidx.compose.foundation.lazy.LazyListScope.itemsIndexedSongs(
    songs: List<Song>,
    content: @Composable (Int, Song) -> Unit,
) {
    items(songs.size, key = { i -> songs[i].sourceId + "|" + songs[i].id + "|" + i }) { i ->
        content(i, songs[i])
    }
}
