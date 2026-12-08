package com.yanchi.music.ui.screens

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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.data.local.SearchHistory
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.UiState
import com.yanchi.music.ui.components.SearchField
import com.yanchi.music.ui.components.SongRow

/** 搜索分类，对齐汽水那一行；只有「歌曲」真的接了，其它不摆假结果 */
private val SEARCH_TABS = listOf("综合", "歌曲", "音乐人", "专辑", "听书")

/** 热门搜索，两列编号，点了直接搜 */
private val HOT_WORDS = listOf(
    "慌啥子嘛", "超级棒棒糖", "茶花开了", "譬如我", "再见吧我的女孩",
    "Teeth", "天下", "法海你不懂爱", "年轮", "疑心病",
)

@Composable
fun SearchScreen(
    state: UiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onPlay: (Song) -> Unit,
    onBack: () -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onLoadMore: () -> Unit = {},
    onBookMode: (Boolean) -> Unit = {},
) {
    var tab by remember { mutableStateOf("综合") }
    // 每次出现新结果就重读一次历史，chips 才会是最新的
    val history = remember(state.results.size, state.loading) { SearchHistory.list() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(22.dp),
                )
            }
            SearchField(
                value = state.query,
                onValueChange = onQueryChange,
                onSubmit = { onSearch(); tab = "综合"; onBookMode(false) },
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))
        SearchTabs(current = tab, onSelect = {
            tab = it
            onBookMode(it == "听书")
            if (it == "听书" && state.query.isNotBlank()) onSearch()
        })

        if (state.message != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = state.message,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Spacer(Modifier.height(10.dp))

        when {
            state.loading -> Box(
                Modifier.fillMaxWidth().padding(top = 70.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
            }

            // 音乐人 / 专辑：不做假页面，直接用当前结果按字段分组，点进去就是按这个名字再搜一次
            tab == "音乐人" || tab == "专辑" -> GroupList(
                label = tab,
                results = state.results,
                onPick = { name ->
                    onQueryChange(name)
                    onSearch()
                    tab = "综合"
                },
            )

            state.results.isEmpty() -> SearchIdle(
                history = history,
                onPick = { word -> onQueryChange(word); onSearch() },
            )

            else -> {
                val listState = rememberLazyListState()
                LaunchedEffect(listState, state.results.size, state.hasMore, state.loadingMore) {
                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                        .collect { last ->
                            if (last >= state.results.size - 3 && state.hasMore && !state.loadingMore && !state.loading) {
                                onLoadMore()
                            }
                        }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    item {
                        Spacer(Modifier.height(4.dp))
                        if (tab == "综合") {
                            Text(
                                text = "共 ${state.results.size} 首 · 来自 ${state.results.map { it.sourceId }.distinct().size} 个源",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
                            )
                        }
                        Text(
                            text = if (state.bookMode) "听书" else "歌曲",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
                        )
                    }
                    items(state.results, key = { it.sourceId + ":" + it.id }) { song ->
                        SongRow(
                            song = song,
                            isCurrent = state.current?.id == song.id,
                            isResolving = state.resolvingId == song.id,
                            onClick = { onPlay(song) },
                            sourceLabel = SourceRegistry.byId(song.sourceId)?.displayName,
                            isFavorite = (song.sourceId + "|" + song.id) in state.favorites,
                            onToggleFavorite = { onToggleFavorite(song) },
                            onPlayNext = { onPlayNext(song) },
                        )
                    }
                    item(key = "__footer") {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = when {
                                    state.loadingMore -> "正在加载下一页…"
                                    !state.hasMore -> "到底了 · 共 ${state.results.size} 首"
                                    else -> "上滑加载更多"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            )
                        }
                    }
                }
            }
        }
        if (state.results.isEmpty() && !state.loading) Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.GroupList(
    label: String,
    results: List<Song>,
    onPick: (String) -> Unit,
) {
    val isArtist = label == "音乐人"
    val groups = remember(results, label) {
        val field: (Song) -> String = if (isArtist) { s -> s.artist } else { s -> s.album }
        results
            .filter { field(it).isNotBlank() }
            .groupBy(field)
            .map { (name, songs) -> Triple(name, songs.size, songs.mapNotNull { it.coverUrl }.firstOrNull()) }
            .sortedWith(compareByDescending<Triple<String, Int, String?>> { it.second }.thenBy { it.first })
    }
    if (groups.isEmpty()) {
        Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
            Text("这类还没有结果", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = if (isArtist)
                "当前 ${results.size} 首结果里出现的歌手，按曲目数排序"
            else
                "当前 ${results.size} 首结果所属的专辑，按曲目数排序",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(groups, key = { it.first }) { (name, count, cover) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable { onPick(name) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(if (isArtist) CircleShape else RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (cover != null) {
                            AsyncImage(
                                model = cover,
                                contentDescription = name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Text(
                                text = name.take(1),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            name,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (isArtist) "$count 首 · 歌手" else "$count 首 · 专辑",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchTabs(current: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SEARCH_TABS.forEach { name ->
            val selected = name == current
            Text(
                text = name,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onBackground
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onSelect(name) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            )
        }
    }
    if (current in listOf("综合", "歌曲")) {
        Box(
            modifier = Modifier
                .padding(start = 8.dp, top = 2.dp)
                .width(18.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun SearchIdle(history: List<String>, onPick: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (history.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "历史搜索",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "清空",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { SearchHistory.clear() }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                history.forEach { word ->
                    Text(
                        text = word,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .clickable { onPick(word) }
                            .padding(horizontal = 13.dp, vertical = 7.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
        }

        Text(
            text = "热门搜索",
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                HOT_WORDS.take(5).forEachIndexed { i, w ->
                    HotRow(index = i + 1, word = w, onPick = onPick)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                HOT_WORDS.drop(5).forEachIndexed { i, w ->
                    HotRow(index = i + 6, word = w, onPick = onPick)
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = "搜一首歌，${SourceRegistry.online().size} 个源一起找。点结果直接播，右侧「下一首」把歌插到当前后面。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
        )
    }
}

@Composable
private fun HotRow(index: Int, word: String, onPick: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onPick(word) }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$index",
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = if (index <= 3) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.width(22.dp),
        )
        Text(
            text = word,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
