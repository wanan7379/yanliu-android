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
import com.yanchi.music.ui.sourceLabel
import com.yanchi.music.ui.components.SearchField
import com.yanchi.music.ui.components.SongRow
import com.yanchi.music.ui.format.formatCount
import com.yanchi.music.ui.format.formatMvDuration

/**
 * 搜索分类：综合 / 歌曲 / MV / 听书 / 电台。
 *
 * 音乐人、专辑不再单开一栏 —— 它们在「综合」里已经是横卡（点进去就是独立页），
 * 再留两个 tab 只是把同一批数据换个排版。听书含听书专辑卡，电台含主播/频道卡。
 */
internal val SEARCH_TABS = listOf("综合", "歌曲", "视频", "MV", "听书", "电台")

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
    /**
     * 一次性切搜索范围。
     *
     * 原来是四个布尔（听书/电台/视频/MV 各一个），切换时按顺序一个个设：点「视频」时
     * `onVideoMode(true)` 之后紧跟的 `onMvMode(false)` 又把范围设回 SONG —— 这就是
     * 「视频 tab 里永远显示没有搜到视频」的真因，搜索确实跑了，但跑的是全源歌曲混合搜。
     */
    onSelectMode: (com.yanchi.music.ui.SearchMode) -> Unit = {},
    /** 点歌手卡：进独立的音乐人页（对齐汽水那套头图+简介+歌曲+专辑），不再只是把名字丢回搜索框 */
    onOpenArtist: (String, String) -> Unit = { _, _ -> },
    /** 点专辑：直接进专辑页，不再把专辑名丢回搜索框 */
    onOpenAlbum: (String, String) -> Unit = { _, _ -> },
    /** 切到「视频」：普通视频（关键词不补 "MV"） */
    /** 切到 MV 分类：音乐视频（关键词按源自己的约定补 "MV"） */
    /** 点一支 MV：盖一层视频页把它放出来 */
    onOpenMv: (MvItem) -> Unit = {},
    /** 视频 / MV 结果滚到底续一页（以前没有，是个死列表） */
    onLoadMoreMv: () -> Unit = {},
) {
    var tab by remember { mutableStateOf("综合") }
    // 热门搜索改吃真实热搜（走 HotWords，拿不到就先不装作有榜）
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
                    if (tab != "综合") {
                        tab = "综合"
                        // 切回综合会自己重搜一遍（setSearchMode 里带），别在这儿再发一次
                        onSelectMode(com.yanchi.music.ui.SearchMode.SONG)
                    } else {
                        onSearch()
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))
        SearchTabs(current = tab, onSelect = { next ->
            if (next != tab) {
                tab = next
                // 一次只切一个范围：视频/MV/听书/电台都是另一条检索线，
                // setSearchMode 内部会在有词的时候自己重搜，这里不再补一次
                onSelectMode(
                    when (next) {
                        "听书" -> com.yanchi.music.ui.SearchMode.AUDIOBOOK
                        "电台" -> com.yanchi.music.ui.SearchMode.RADIO
                        "视频" -> com.yanchi.music.ui.SearchMode.VIDEO
                        "MV" -> com.yanchi.music.ui.SearchMode.MV
                        else -> com.yanchi.music.ui.SearchMode.SONG
                    },
                )
            }
        })

        if (state.notice != null) {
            Spacer(Modifier.height(10.dp))
            val tint = when (state.notice.kind) {
                com.yanchi.music.ui.NoticeKind.Network -> Color(0xFFE5534B)
                com.yanchi.music.ui.NoticeKind.Login -> Color(0xFF5B8DEF)
                else -> MaterialTheme.colorScheme.primary
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = state.notice.text,
                    fontSize = 12.sp,
                    color = tint,
                    maxLines = 3,
                    modifier = Modifier.weight(1f, fill = false),
                )
                // 搜索页以前只把文案画出来，actionLabel 从来没机会露脸；
                // 现在带动作的提示（重试）在这里给一个小胶囊
                val act = state.notice.actionLabel
                val run = state.notice.onAction
                if (act != null && run != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = act,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(tint)
                            .clickable { run.invoke() }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        when {
            state.loading -> Box(
                Modifier.fillMaxWidth().padding(top = 70.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
            }

            // 视频：问的是「这个词的普通视频」，MV tab 问的是「这个词的 MV」——
            // 差别由中间层按槽位转给源（B 站会补 / 不补 "MV"），界面不再关心
            tab == "视频" -> if (state.videoItems.isNotEmpty()) {
                MvList(
                    items = state.videoItems,
                    sourceLabel = videoSourceLabels(),
                    hasMore = state.videoSearchHasMore,
                    loadingMore = state.loadingMore,
                    onLoadMore = onLoadMoreMv,
                ) { mv -> onOpenMv(mv) }
            } else {
                Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = when {
                            state.query.isBlank() -> "搜点东西：视频会按「视频主力源 → 其余」依次问"
                            // 「源全关了」和「关键词没命中」是两件事。前者由中间层收敛成
                            // SourceOff 提示显示在上面那条 notice 里，这里不重复第二份判断
                            else -> "没有搜到视频"
                        },
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // MV：同一套视频搜索，但范围收成音乐视频（槽位是 MV）
            tab == "MV" -> if (state.mvItems.isNotEmpty()) {
                MvList(
                    items = state.mvItems,
                    sourceLabel = videoSourceLabels(),
                    hasMore = state.mvSearchHasMore,
                    loadingMore = state.loadingMore,
                    onLoadMore = onLoadMoreMv,
                ) { mv -> onOpenMv(mv) }
            } else {
                Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = when {
                            state.query.isBlank() -> "搜点东西：MV 会按「MV 主力源 → 其余」依次问"
                            else -> "没有搜到 MV"
                        },
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 音乐人 / 专辑：优先用网易云的真实艺人/专辑结果；拿不到才退回按歌曲字段聚合
            tab == "音乐人" -> if (state.artists.isNotEmpty()) {
                ArtistList(state.artists) { hit -> onOpenArtist(hit.id, hit.sourceId) }
            } else GroupList(
                label = tab,
                results = state.results,
                onPick = { name ->
                    onQueryChange(name); tab = "综合"
                    onSelectMode(com.yanchi.music.ui.SearchMode.SONG)
                    onSearch()
                },
            )

            tab == "专辑" -> if (state.albums.isNotEmpty()) {
                AlbumList(state.albums) { hit -> onOpenAlbum(hit.id, hit.sourceId) }
            } else GroupList(
                label = tab,
                results = state.results,
                onPick = { name ->
                    onQueryChange(name); tab = "综合"
                    onSelectMode(com.yanchi.music.ui.SearchMode.SONG)
                    onSearch()
                },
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
                                ArtistStrip(state.artists) { hit -> onOpenArtist(hit.id, hit.sourceId) }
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
                            text = state.searchMode.label,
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

/**
 * 这一屏结果可能来自哪些视频站：按**已开启的源**算。
 *
 * 以前这里写死 `if (soda 开着) "B 站 · 抖音" else "B 站"`——把 B 站关了、只留抖音，
 * 列表头上仍然写「B 站 · 抖音」，空态还会说「B 站现在是关着的」。
 */
private fun videoSourceLabels(): String {
    val on = com.yanchi.music.data.source.SourceRegistry
        .enabled(com.yanchi.music.data.source.MediaKind.VIDEO)
    return if (on.isEmpty()) "没有开着的视频站" else on.joinToString(" · ") { sourceLabel(it.id) }
}
