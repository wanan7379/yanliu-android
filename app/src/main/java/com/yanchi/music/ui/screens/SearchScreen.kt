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

/**
 * 搜索分类：综合 / 歌曲 / MV / 听书 / 电台。
 *
 * 音乐人、专辑不再单开一栏 —— 它们在「综合」里已经是横卡（点进去就是独立页），
 * 再留两个 tab 只是把同一批数据换个排版。听书含听书专辑卡，电台含主播/频道卡。
 */
private val SEARCH_TABS = listOf("综合", "歌曲", "视频", "MV", "听书", "电台")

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
    onRadioMode: (Boolean) -> Unit = {},
    /** 点歌手卡：进独立的音乐人页（对齐汽水那套头图+简介+歌曲+专辑），不再只是把名字丢回搜索框 */
    onOpenArtist: (String) -> Unit = {},
    /** 点专辑：直接进专辑页，不再把专辑名丢回搜索框 */
    onOpenAlbum: (String, String) -> Unit = { _, _ -> },
    /** 切到「视频」：同样是 B 站那条线，但关键词不补 "MV" */
    onVideoMode: (Boolean) -> Unit = {},
    /** 切到 MV 分类：只让 B 站视频这条线出结果 */
    onMvMode: (Boolean) -> Unit = {},
    /** 点一支 MV：盖一层视频页把它放出来 */
    onOpenMv: (MvItem) -> Unit = {},
) {
    var tab by remember { mutableStateOf("综合") }
    // 热门搜索改吃真实热搜（B 站搜索广场），拉到之前先别装作有榜
    var hot by remember { mutableStateOf<HotWords.Result?>(null) }
    LaunchedEffect(Unit) { if (hot == null) hot = HotWords.load() }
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
                onSubmit = {
                    onSearch(); tab = "综合"; onBookMode(false); onRadioMode(false)
                    onMvMode(false); onVideoMode(false)
                },
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))
        SearchTabs(current = tab, onSelect = {
            tab = it
            onBookMode(it == "听书")
            onRadioMode(it == "电台")
            onVideoMode(it == "视频")
            onMvMode(it == "MV")
            // 换分类要重新搜一遍：听书/电台/视频/MV 各是另一条检索线，不能拿歌曲结果顶上
            if ((it == "听书" || it == "电台" || it == "视频" || it == "MV") && state.query.isNotBlank()) onSearch()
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

            // 视频：和 MV 同一条 B 站搜索线，只是关键词不补 "MV" —— 出来的是普通视频
            tab == "视频" -> if (state.videoItems.isNotEmpty()) {
                MvList(state.videoItems) { mv -> onOpenMv(mv) }
            } else {
                Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (state.query.isBlank()) "搜点东西，视频走 B 站那条线" else "没有搜到视频",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // MV：只走 B 站视频搜索，别的站拿不到可播地址
            tab == "MV" -> if (state.mvItems.isNotEmpty()) {
                MvList(state.mvItems) { mv -> onOpenMv(mv) }
            } else {
                Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (state.query.isBlank()) "搜点东西，MV 走 B 站那条线" else "没有搜到 MV",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 音乐人 / 专辑：优先用网易云的真实艺人/专辑结果；拿不到才退回按歌曲字段聚合
            tab == "音乐人" -> if (state.artists.isNotEmpty()) {
                ArtistList(state.artists) { hit -> onOpenArtist(hit.id) }
            } else GroupList(
                label = tab,
                results = state.results,
                onPick = { name -> onQueryChange(name); onSearch(); tab = "综合" },
            )

            tab == "专辑" -> if (state.albums.isNotEmpty()) {
                AlbumList(state.albums) { hit -> onOpenAlbum(hit.id, hit.sourceId) }
            } else GroupList(
                label = tab,
                results = state.results,
                onPick = { name -> onQueryChange(name); onSearch(); tab = "综合" },
            )

            state.results.isEmpty() -> SearchIdle(
                history = history,
                hot = hot,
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
                    if ((tab == "综合" || tab == "听书" || tab == "电台") &&
                        (state.artists.isNotEmpty() || state.albums.isNotEmpty())
                    ) {
                        if (tab == "综合" && state.artists.isNotEmpty()) {
                            item(key = "__artists") {
                                ArtistStrip(state.artists) { hit -> onOpenArtist(hit.id) }
                            }
                        }
                        if (tab == "综合" && state.mvItems.isNotEmpty()) {
                            item(key = "__mvs") {
                                MvStrip(state.mvItems) { mv -> onOpenMv(mv) }
                            }
                        }
                        if (state.albums.isNotEmpty()) {
                            item(key = "__albums") {
                                AlbumStrip(
                                    items = state.albums,
                                    label = when {
                                        tab == "听书" -> "听书专辑"
                                        tab == "电台" -> "电台主播 · 频道"
                                        else -> "专辑"
                                    },
                                    onOpen = { hit -> onOpenAlbum(hit.id, hit.sourceId) },
                                )
                            }
                        }
                    }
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
                            text = when {
                                state.bookMode -> "听书"
                                state.radioMode -> "电台"
                                else -> "歌曲"
                            },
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
private fun SearchIdle(
    history: List<String>,
    hot: HotWords.Result?,
    onPick: (String) -> Unit,
) {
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

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "热门搜索",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = when {
                    hot == null -> "正在拉"
                    hot?.from.isNullOrBlank() -> "没取到"
                    else -> hot?.from.orEmpty()
                },
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        Spacer(Modifier.height(10.dp))
        val words = hot?.words.orEmpty()
        if (words.isEmpty()) {
            Text(
                text = if (hot == null) "稍等，正在取当天热搜…" else "热词没取到，直接打字搜也行",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    words.take(5).forEachIndexed { i, w ->
                        HotRow(index = i + 1, word = w, onPick = onPick)
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    words.drop(5).take(5).forEachIndexed { i, w ->
                        HotRow(index = i + 6, word = w, onPick = onPick)
                    }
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

/** 综合页顶部的歌手横排：真艺人头像 + 名字 + 曲目数 */
@Composable
private fun ArtistStrip(items: List<ArtistHit>, onPick: (ArtistHit) -> Unit) {
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(
            "歌手",
            fontSize = 15.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(start = 6.dp, end = 6.dp),
        ) {
            items(items, key = { it.id }) { a ->
                Column(
                    Modifier.width(82.dp).clip(RoundedCornerShape(14.dp))
                        .clickable { onPick(a) }.padding(bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(66.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (a.coverUrl != null) {
                            AsyncImage(model = a.coverUrl, contentDescription = a.name, modifier = Modifier.fillMaxSize())
                        } else {
                            Text(a.name.take(1), fontSize = 22.sp, fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(a.name, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (a.songCount > 0) "${a.songCount} 首" else "歌手",
                        fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

/** 综合页顶部的专辑横排：方形封面 + 专辑名 + 歌手 */
@Composable
private fun AlbumStrip(
    items: List<AlbumHit>,
    label: String = "专辑",
    onOpen: (AlbumHit) -> Unit,
) {
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        Text(
            label,
            fontSize = 15.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(start = 6.dp, end = 6.dp),
        ) {
            // key 用「源:id」：荔枝主播 id 和蜻蜓频道 id 都是纯数字，只用 id 会撞 key 崩掉横排
            items(items, key = { "${it.sourceId}:${it.id}" }) { al ->
                Column(
                    Modifier.width(104.dp).clip(RoundedCornerShape(14.dp))
                        .clickable { onOpen(al) },
                ) {
                    Box(
                        Modifier.size(104.dp).clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        if (al.coverUrl != null) {
                            AsyncImage(model = al.coverUrl, contentDescription = al.name, modifier = Modifier.fillMaxSize())
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(al.name, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            // 蜻蜓频道卡拿不到集数（要进详情页才知道），这时只显示主播名，不摆一个「0 集」
                            if (al.artist.isNotBlank()) append(al.artist)
                            if (al.size > 0) {
                                if (al.artist.isNotBlank()) append(" · ")
                                append(
                                    "${al.size} " + when (al.kind) {
                                        "audiobook" -> "集"
                                        "radio" -> "个节目"
                                        else -> "首"
                                    }
                                )
                            }
                            if (isEmpty()) append(
                                when (al.kind) {
                                    "audiobook" -> "音频专辑"
                                    "radio" -> "电台主播"
                                    else -> "专辑"
                                }
                            )
                        },
                        fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

/** 「音乐人」tab 的竖列表 */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ArtistList(
    items: List<ArtistHit>,
    onPick: (ArtistHit) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(items, key = { it.id }) { a ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable { onPick(a) }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(46.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (a.coverUrl != null) {
                        AsyncImage(model = a.coverUrl, contentDescription = a.name, modifier = Modifier.fillMaxSize())
                    } else {
                        Text(a.name.take(1), fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(a.name, fontSize = 14.5.sp, fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            if (a.alias.isNotBlank()) append(a.alias).append(" · ")
                            append("${a.songCount} 首 · ${a.albumCount} 张专辑")
                        },
                        fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 「专辑」tab 的竖列表 */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.AlbumList(
    items: List<AlbumHit>,
    onOpen: (AlbumHit) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(items, key = { it.id }) { al ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable { onOpen(al) }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(52.dp).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    if (al.coverUrl != null) {
                        AsyncImage(model = al.coverUrl, contentDescription = al.name, modifier = Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(al.name, fontSize = 14.5.sp, fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (al.artist.isNotBlank()) "${al.artist} · ${al.size} ${when (al.kind) { "audiobook" -> "集"; "radio" -> "个节目"; else -> "首" }}"
                        else "${al.size} ${when (al.kind) { "audiobook" -> "集"; "radio" -> "个节目"; else -> "首" }}",
                        fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 综合页的 MV 横卡：封面 16:9 + 时长角标 + 播放量 */
@Composable
private fun MvStrip(items: List<MvItem>, onOpen: (MvItem) -> Unit) {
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
            items(items, key = { it.id }) { mv -> MvCard(mv, 208.dp) { onOpen(mv) } }
        }
    }
}

/** MV 分类的竖排列表 */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.MvList(
    items: List<MvItem>,
    onOpen: (MvItem) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "__mv_head") {
            Text(
                text = "共 ${items.size} 条 · 来自 B 站",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
            )
        }
        items(items, key = { it.id }) { mv -> MvCard(mv, null) { onOpen(mv) } }
    }
}

@Composable
private fun MvCard(mv: MvItem, fixedWidth: androidx.compose.ui.unit.Dp?, onClick: () -> Unit) {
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
                Text(
                    text = formatCount(mv.playCount) + " ▶",
                    fontSize = 10.sp,
                    color = androidx.compose.ui.graphics.Color.White,
                )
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
private fun formatCount(n: Long): String = when {
    n >= 100_000_000L -> String.format("%.1f亿", n / 100_000_000.0)
    n >= 10_000L -> "${n / 10_000}万"
    n > 0 -> n.toString()
    else -> "0"
}

private fun formatMvDuration(ms: Long): String {
    val sec = ms / 1000
    val m = sec / 60
    val s = sec % 60
    return if (m >= 60) String.format("%d:%02d:%02d", m / 60, m % 60, s)
    else String.format("%d:%02d", m, s)
}
