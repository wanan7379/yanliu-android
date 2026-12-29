package com.yanchi.music.ui.screens.search


import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.data.local.SearchHistory
import androidx.compose.foundation.lazy.LazyRow
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.ArtistHit
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.search.HotWords
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.UiState
import com.yanchi.music.ui.components.SearchField
import com.yanchi.music.ui.components.SongRow
import com.yanchi.music.ui.format.formatCount
import com.yanchi.music.ui.format.formatMvDuration

/** 综合页的 MV 横卡：封面 16:9 + 时长角标 + 播放量 */
@Composable
internal fun MvStrip(items: List<MvItem>, onOpen: (MvItem) -> Unit) {
    // key 必须**一屏内唯一**：以前只拿 `MvItem.id`，而「同一条视频进了两页 / 两个来源」时
    // id 会重复，LazyRow 直接抛 `Key "…" was already used` 把 App 干掉
    // （2026-12-29 真机日志：Key "7721796910541849371" was already used）。
    // 现在先按 `sourceId:id` 去重，key 也用同一串：跨站同 id（两站都是数字 id）也不会撞。
    val rows = items.distinctBy { it.sourceId + ":" + it.id }
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Text(
            text = "MV",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(start = 6.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(rows, key = { it.sourceId + ":" + it.id }) { mv -> MvCard(mv, 208.dp) { onOpen(mv) } }
        }
    }
}

/**
 * 视频 / MV 搜索结果列表。滚到接近底部就 [onLoadMore] 续一页 ——
 * 以前这里是个死列表，B 站开着也翻不动，用户反馈的"滚到底不加载下一页"就是它。
 */
@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.MvList(
    items: List<MvItem>,
    sourceLabel: String = "B 站",
    hasMore: Boolean = false,
    loadingMore: Boolean = false,
    onLoadMore: () -> Unit = {},
    onOpen: (MvItem) -> Unit,
) {
    // 同上：翻页时下一页和上一页可能重叠（抖音 feed 是「换一批」语义，没有页码），
    // 同一个 aweme_id 出现两次就让 LazyColumn 抛重复 key。渲染前按源+id 去重。
    val rows = items.distinctBy { it.sourceId + ":" + it.id }
    val listState = rememberLazyListState()
    LaunchedEffect(listState, items.size, hasMore, loadingMore) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                if (hasMore && !loadingMore && items.isNotEmpty() && last >= rows.size - 3) onLoadMore()
            }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "__mv_head") {
            Text(
                text = "共 ${rows.size} 条 · 来自 $sourceLabel" +
                    if (loadingMore) " · 正在加载下一页…" else "",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
            )
        }
        items(rows, key = { it.sourceId + ":" + it.id }) { mv -> MvCard(mv, null) { onOpen(mv) } }
    }
}

@Composable
internal fun MvCard(mv: MvItem, fixedWidth: androidx.compose.ui.unit.Dp?, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .then(if (fixedWidth != null) Modifier.width(fixedWidth) else Modifier.fillMaxWidth())
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() },
    ) {
        Box(
            modifier = Modifier
                .then(if (fixedWidth != null) Modifier.width(fixedWidth).height(fixedWidth / 16f * 9f)
                else Modifier.fillMaxWidth().height(190.dp))
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (mv.coverUrl != null) {
                AsyncImage(
                    model = mv.coverUrl,
                    contentDescription = mv.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (mv.paid) {
                com.yanchi.music.ui.components.PaidBadge(
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                )
            }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(androidx.compose.ui.graphics.Color(0xCC000000))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 播放量拿不到时不要硬写「0 ▶」，那等于告诉用户这条没人看
                if (mv.playCount > 0) {
                    Text(
                        text = formatCount(mv.playCount) + " ▶",
                        fontSize = 10.sp,
                        color = androidx.compose.ui.graphics.Color.White,
                    )
                }
                if (mv.durationMs > 0) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = formatMvDuration(mv.durationMs),
                        fontSize = 10.sp,
                        color = androidx.compose.ui.graphics.Color.White,
                    )
                }
            }
        }
        Text(
            text = mv.title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
        Text(
            text = mv.author,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 2.dp),
        )
    }
}

/** 17800365 → 1780万 */
