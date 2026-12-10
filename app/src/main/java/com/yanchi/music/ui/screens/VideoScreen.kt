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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.ui.components.PaidBadge
import com.yanchi.music.ui.theme.Palette

/**
 * 底部导航「视频」这一栏：上下滑全屏视频流，一屏一条。
 *
 * 数据由 MusicViewModel 的 loadVideo 提供：B 站综合热门先出，抖音推荐流在后面现签并入。
 * 两条来源的 id 已经去重（同 id 或同「标题|作者」）。
 */
@Composable
fun VideoScreen(
    video: List<MvItem>,
    loading: Boolean,
    error: String?,
    onOpen: (MvItem) -> Unit,
    onLoad: () -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 首次进这一栏自己去取，别等用户下拉
    LaunchedEffect(video.size) {
        if (video.isEmpty() && !loading) onLoad()
    }

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (video.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loading) {
                    CircularProgressIndicator(
                        color = Palette.Amber,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(26.dp),
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            error ?: "视频流还没取到",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "点这里重试",
                            fontSize = 13.sp,
                            color = Palette.Amber,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onLoad() }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            return@Box
        }

        val pagerState = rememberPagerState(pageCount = { video.size })
        LaunchedEffect(pagerState.currentPage, video.size) {
            if (pagerState.currentPage >= video.size - 2) onLoadMore()
        }
        VerticalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { index ->
            val item = video[index]
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black)
                    .clickable { onOpen(item) },
            ) {
                AsyncImage(
                    model = item.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.12f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.86f),
                            )
                        )
                    )
                )
                Text(
                    text = item.author.ifBlank {
                        if (item.sourceId == "douyin") "抖音" else "B 站"
                    },
                    fontSize = 10.sp,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
                if (item.paid) {
                    PaidBadge(modifier = Modifier.align(Alignment.TopEnd).padding(14.dp))
                }
                Column(Modifier.align(Alignment.BottomStart).padding(16.dp).fillMaxWidth(0.8f)) {
                    Text(
                        text = item.title,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${formatCount(item.playCount)} 播放 · ${formatMvDuration(item.durationMs)}",
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.66f),
                        )
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 18.dp)
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Palette.Amber),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "播放",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
    }
}

private fun formatCount(n: Long): String = when {
    n >= 100_000_000 -> String.format("%.1f亿", n / 100_000_000.0)
    n >= 10_000 -> String.format("%.1f万", n / 10_000.0)
    n > 0 -> n.toString()
    else -> "0"
}

private fun formatMvDuration(ms: Long): String {
    if (ms <= 0L) return "--:--"
    val total = ms / 1000
    val m = total / 60
    val s = total % 60
    return if (m >= 60) String.format("%d:%02d:%02d", m / 60, m % 60, s) else String.format("%d:%02d", m, s)
}
