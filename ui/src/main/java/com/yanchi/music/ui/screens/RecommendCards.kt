package com.yanchi.music.ui.screens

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SentimentSatisfied
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.DiscoverTab
import com.yanchi.music.ui.components.PaidBadge
import com.yanchi.music.ui.theme.Palette
import kotlinx.coroutines.launch
import com.yanchi.music.ui.format.formatCount
import com.yanchi.music.ui.format.formatMvDuration

/**
 * 发现页的卡片：MV 格、专辑格/行、播客格、推荐大卡、最近播放卡。
 */

internal data class RecommendItem(
    val title: String,
    val subtitle: String,
    val keyword: String,
    val colors: List<Color>,
    val icon: ImageVector,
    val artist: Boolean = false,
    val coverUrl: String? = null,
)

@Composable
internal fun MvCell(mv: MvItem, onClick: (MvItem) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clickable { onClick(mv) }) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(96.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = mv.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            ) {
                Text(formatMvDuration(mv.durationMs), fontSize = 9.sp, color = Color.White)
            }
            if (mv.paid) {
                PaidBadge(
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = mv.title,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = mv.author,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 听后/电台方格卡（三列用） */

@Composable
internal fun AlbumCell(hit: AlbumHit, onClick: (AlbumHit) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clickable { onClick(hit) }) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(126.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = hit.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (hit.paid) {
                PaidBadge(
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = hit.name,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (hit.artist.isNotBlank()) {
            Text(
                text = hit.artist,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 横排电台行 */

@Composable
internal fun AlbumRow(hit: AlbumHit, onClick: () -> Unit) {
    com.yanchi.music.ui.components.MediaRow(
        title = hit.name,
        subtitle = hit.artist.ifBlank { null },
        leading = {
            AsyncImage(
                model = hit.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
        },
        trailing = {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = Palette.Amber.copy(alpha = 0.8f),
                modifier = Modifier.size(18.dp),
            )
        },
        onClick = onClick,
        padH = 0.dp,
        padV = 6.dp,
        gap = 10.dp,
        titleSize = 14.sp,
        titleLineHeight = 19.sp,
        titleMaxLines = 2,
        titleWeight = FontWeight.Medium,
        titleColor = MaterialTheme.colorScheme.onBackground,
    )
}

/** 主播单元：圆头像 + 名字 + 粉丝数 */

@Composable
internal fun HostCell(hit: AlbumHit, onClick: () -> Unit) {
    Column(
        modifier = Modifier.width(84.dp).clickable(onClick = onClick).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AsyncImage(
            model = hit.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(56.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = hit.name,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
        )
        if (hit.artist.isNotBlank()) {
            Text(
                text = hit.artist,
                fontSize = 9.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal val CARD_COLORS = listOf(
    listOf(Color(0xFF141013), Color(0xFF201A1C)),
    listOf(Color(0xFF17120F), Color(0xFF241C17)),
    listOf(Color(0xFF101418), Color(0xFF181F24)),
    listOf(Color(0xFF121612), Color(0xFF1B211A)),
    listOf(Color(0xFF15121A), Color(0xFF1D1824)),
    listOf(Color(0xFF191010), Color(0xFF251818)),
)

internal val CARD_ICONS = listOf(
    Icons.Rounded.MusicNote,
    Icons.Rounded.GraphicEq,
    Icons.Rounded.Nightlight,
    Icons.Rounded.Mic,
    Icons.Rounded.SentimentSatisfied,
    Icons.Rounded.QueueMusic,
)

@Composable
internal fun RecommendCard(card: RecommendItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    com.yanchi.music.ui.components.MediaCard(
        title = card.title,
        subtitle = card.subtitle,
        onClick = onClick,
        modifier = modifier,
        height = 124.dp,
        corner = 18.dp,
        coverUrl = card.coverUrl,
        gradient = card.colors,
        coverAlpha = 0.42f,
        badge = card.icon,
        titleSize = 19,
        subtitleSize = 11,
        titleMaxLines = 1,
    )
}

@Composable
internal fun HistoryCard(song: Song, onClick: () -> Unit) {
    com.yanchi.music.ui.components.MediaCard(
        title = song.title,
        subtitle = song.artist,
        onClick = onClick,
        width = 112.dp,
        height = 148.dp,
        corner = 16.dp,
        coverUrl = song.coverUrl,
    )
}
