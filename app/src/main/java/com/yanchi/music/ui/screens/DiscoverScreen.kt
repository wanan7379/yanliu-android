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
import com.yanchi.music.ui.theme.Palette
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 发现页：顶部一条常驻导航条「推荐 / 视频 / MV / 听书 / 电台」，下面按分类换内容。
 *
 * - 推荐：原来那一屏（今日推荐卡 + 最近播放）；下拉刷新只作用于这一栏
 * - 视频：上下滑的视频流（B 站综合热门，抖音并入后在 ViewModel 里去重）
 * - MV：B 站音乐区榜单（推荐）+ 站内搜索子分类，双列
 * - 听书：蜻蜓真实分类（热销榜 + 小说/儿童/文化/情感/教育/历史/脱口秀/评书）
 * - 电台：荔枝主播（限两行、左右滑）+ 蜻蜓电台列表（按地区/网络台切）
 * 非视频栏右下角有回顶按钮，浮在底部导航条上方。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(
    history: List<Song>,
    onOpenSearch: () -> Unit,
    onPickWord: (String) -> Unit,
    onPlay: (Song) -> Unit,
    tab: DiscoverTab = DiscoverTab.RECOMMEND,
    video: List<MvItem> = emptyList(),
    mv: List<MvItem> = emptyList(),
    mvCat: String = "推荐",
    mvCats: List<String> = emptyList(),
    bookCat: String = "hot",
    bookCats: List<Pair<String, String>> = emptyList(),
    bookModules: List<Pair<String, List<AlbumHit>>> = emptyList(),
    hosts: List<AlbumHit> = emptyList(),
    radios: List<AlbumHit> = emptyList(),
    radioRegions: List<Pair<String, String>> = emptyList(),
    radioRegion: String = "hot",
    tabLoading: Boolean = false,
    tabHasMore: Boolean = true,
    tabError: String? = null,
    onTab: (DiscoverTab) -> Unit = {},
    onMvCat: (String) -> Unit = {},
    onBookCat: (String) -> Unit = {},
    onRadioRegion: (String) -> Unit = {},
    onLoadMore: () -> Unit = {},
    onOpenMv: (MvItem) -> Unit = {},
    onOpenAlbum: (AlbumHit) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cards by remember { mutableStateOf<List<RecommendItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }

    fun applyLive(list: List<com.yanchi.music.data.discover.HotRecommend.Card>) {
        cards = list.mapIndexed { i, c ->
            RecommendItem(
                title = c.title,
                subtitle = c.subtitle,
                keyword = c.keyword,
                colors = CARD_COLORS[i % CARD_COLORS.size],
                icon = CARD_ICONS[i % CARD_ICONS.size],
                artist = false,
                coverUrl = c.coverUrl,
            )
        }
        failed = null
    }

    LaunchedEffect(Unit) {
        com.yanchi.music.data.discover.HotRecommend.cached(context)?.let {
            applyLive(it)
            return@LaunchedEffect
        }
        loading = true
        val live = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.yanchi.music.data.discover.HotRecommend.load()
        }
        loading = false
        if (live.isNullOrEmpty()) {
            failed = "推荐没拉下来，检查网络或音源登录态"
        } else {
            com.yanchi.music.data.discover.HotRecommend.save(context, live)
            applyLive(live)
        }
    }

    // 切到非推荐分类时把那一栏的数据拉起来（ViewModel 有 loadedFor 判断，来回切不重复打）
    LaunchedEffect(tab) { if (tab != DiscoverTab.RECOMMEND) onTab(tab) }

    val listState = rememberLazyListState()
    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearBottom) { if (nearBottom && tab != DiscoverTab.VIDEO) onLoadMore() }
    val showToTop by remember { derivedStateOf { listState.firstVisibleItemIndex > 4 } }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .clip(RoundedCornerShape(23.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                .clickable(onClick = onOpenSearch)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "搜索歌手、歌曲或专辑名",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DiscoverTab.entries.forEach { t ->
                val on = t == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(
                            if (on) Palette.Amber.copy(alpha = 0.88f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                        )
                        .clickable { onTab(t) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = t.label,
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        color = if (on) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        Box(Modifier.fillMaxSize()) {
            if (tab == DiscoverTab.VIDEO) {
                VideoFeed(
                    video = video,
                    loading = tabLoading,
                    error = tabError,
                    onOpen = onOpenMv,
                    onLoadMore = onLoadMore,
                )
            } else {
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = {
                        refreshing = true
                        scope.launch {
                            val live = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.yanchi.music.data.discover.HotRecommend.load()
                            }
                            refreshing = false
                            if (live.isNullOrEmpty()) {
                                failed = if (cards.isEmpty()) "推荐没拉下来，检查网络或音源登录态"
                                else "刷新失败，仍显示上次的推荐"
                            } else {
                                com.yanchi.music.data.discover.HotRecommend.save(context, live)
                                applyLive(live)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(bottom = 96.dp),
                    ) {
                        if (tabLoading && mv.isEmpty() && bookModules.isEmpty() && hosts.isEmpty() && radios.isEmpty()) {
                            item(key = "loading") { TabLoading("正在取${tab.label}…") }
                        }
                        if (tabError != null && mv.isEmpty() && bookModules.isEmpty() &&
                            hosts.isEmpty() && radios.isEmpty()
                        ) {
                            item(key = "empty") { TabEmpty(tabError) }
                        }

                        when (tab) {
                            DiscoverTab.RECOMMEND, DiscoverTab.VIDEO -> Unit

                            DiscoverTab.MV -> {
                                item(key = "mv:cats") {
                                    ChipRow(
                                        options = mvCats.map { it to it },
                                        selected = mvCat,
                                        onPick = onMvCat,
                                    )
                                }
                                mv.chunked(2).forEachIndexed { idx, pair ->
                                    item(key = "mv:row:$idx") {
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            pair.forEach { m -> MvCell(m, onOpenMv, Modifier.weight(1f)) }
                                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }

                            DiscoverTab.BOOK -> {
                                item(key = "bk:cats") {
                                    ChipRow(
                                        options = listOf("热销榜" to "hot") + bookCats,
                                        selected = bookCat,
                                        onPick = onBookCat,
                                    )
                                }
                                bookModules.forEach { (name, list) ->
                                    if (bookModules.size > 1) {
                                        item(key = "bk:head:$name") {
                                            Text(
                                                text = name,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onBackground,
                                            )
                                        }
                                    }
                                    items(list.chunked(3), key = { row -> "bk:$name:" + row.joinToString(",") { it.id } }) { row ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            row.forEach { b -> AlbumCell(b, onOpenAlbum, Modifier.weight(1f)) }
                                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }

                            DiscoverTab.RADIO -> {
                                if (hosts.isNotEmpty()) {
                                    item(key = "rd:head") {
                                        Text(
                                            text = "主播 · ${hosts.size}",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onBackground,
                                        )
                                    }
                                    // 限两行：每个 item 竖着放两个主播，多的左右滑
                                    item(key = "rd:hosts") {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            items(hosts.chunked(2), key = { col -> col.joinToString(",") { it.id } }) { col ->
                                                Column(Modifier.width(84.dp)) {
                                                    col.forEach { h -> HostCell(h, onClick = { onOpenAlbum(h) }) }
                                                }
                                            }
                                        }
                                    }
                                }
                                item(key = "rd:title") {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "电台",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onBackground,
                                    )
                                }
                                item(key = "rd:chips") {
                                    ChipRow(
                                        options = listOf("热门" to "hot") + radioRegions,
                                        selected = radioRegion,
                                        onPick = onRadioRegion,
                                    )
                                }
                                items(radios, key = { "rd:" + it.id }) { r ->
                                    AlbumRow(r, onClick = { onOpenAlbum(r) })
                                }
                            }
                        }

                        if (tabHasMore && (tab == DiscoverTab.MV || tab == DiscoverTab.RADIO) &&
                            (mv.isNotEmpty() || hosts.isNotEmpty())
                        ) {
                            item(key = "more") {
                                Box(Modifier.fillMaxWidth().height(46.dp), contentAlignment = Alignment.Center) {
                                    if (tabLoading) {
                                        CircularProgressIndicator(
                                            color = Palette.Amber,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    } else {
                                        Text(
                                            "上滑继续加载",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        if (tab == DiscoverTab.RECOMMEND) {
                            item {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "为你推荐，每天来点新模式",
                                    fontSize = 22.sp,
                                    lineHeight = 28.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${SourceRegistry.online().size} 个源一起搜 · 拿不到直链自动跨源找同款",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            if (cards.isEmpty()) {
                                item {
                                    Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            if (loading) {
                                                CircularProgressIndicator(
                                                    color = Palette.Amber,
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.size(26.dp),
                                                )
                                                Spacer(Modifier.height(10.dp))
                                                Text(
                                                    "正在取今日推荐…",
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            } else {
                                                Text(
                                                    failed ?: "还没有推荐数据",
                                                    fontSize = 13.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                Spacer(Modifier.height(6.dp))
                                                Text("下拉刷新一次", fontSize = 12.sp, color = Palette.Amber)
                                            }
                                        }
                                    }
                                }
                            }

                            items(cards.chunked(2)) { pair ->
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    pair.forEach { card ->
                                        RecommendCard(
                                            card = card,
                                            onClick = { onPickWord(card.keyword) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }

                            if (history.isNotEmpty()) {
                                item {
                                    Spacer(Modifier.height(6.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "最近播放",
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onBackground,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = "${history.size} 首",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                item {
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        items(history.take(12), key = { it.sourceId + ":" + it.id }) { song ->
                                            HistoryCard(song = song, onClick = { onPlay(song) })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (showToTop && tab != DiscoverTab.VIDEO) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 2.dp, bottom = 10.dp)
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f))
                        .clickable { scope.launch { listState.animateScrollToItem(0) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = "回到顶部",
                        tint = Palette.Amber,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

/**
 * 上下滑的视频流。每屏一大张封面 + 标题/作者/播放量，滑到倒数第二条自动续页。
 * 现在数据是 B 站综合热门；抖音那一路的签名得在页面里现算，接口补上后在这里按 id 去重合并。
 */
@Composable
private fun VideoFeed(
    video: List<MvItem>,
    loading: Boolean,
    error: String?,
    onOpen: (MvItem) -> Unit,
    onLoadMore: () -> Unit,
) {
    if (video.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) {
                CircularProgressIndicator(color = Palette.Amber, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
            } else {
                Text(
                    error ?: "视频流还没取到，下拉再试",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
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
                .padding(vertical = 4.dp)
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
                        listOf(Color.Black.copy(alpha = 0.12f), Color.Transparent, Color.Black.copy(alpha = 0.86f))
                    )
                )
            )
            Text(
                text = item.author.ifBlank { "B 站" },
                fontSize = 10.sp,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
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
                Text(
                    text = "${formatCount(item.playCount)} 播放 · ${formatMvDuration(item.durationMs)}",
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.66f),
                )
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 18.dp)
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Palette.Amber.copy(alpha = 0.9f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }
    }
}

/** 一横排可点选的分类 chips */
@Composable
private fun ChipRow(options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options, key = { it.second + it.first }) { (label, id) ->
            val on = id == selected
            Box(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (on) Palette.Amber.copy(alpha = 0.18f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    )
                    .clickable { onPick(id) }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    color = if (on) Palette.Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun TabLoading(text: String) {
    Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Palette.Amber, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(8.dp))
            Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TabEmpty(text: String) {
    Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Text("下拉刷新一次", fontSize = 12.sp, color = Palette.Amber)
        }
    }
}

/** MV 卡（双列用） */
@Composable
private fun MvCell(mv: MvItem, onClick: (MvItem) -> Unit, modifier: Modifier = Modifier) {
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
private fun AlbumCell(hit: AlbumHit, onClick: (AlbumHit) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clickable { onClick(hit) }) {
        AsyncImage(
            model = hit.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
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
private fun AlbumRow(hit: AlbumHit, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = hit.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = hit.name,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (hit.artist.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = hit.artist,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            tint = Palette.Amber.copy(alpha = 0.8f),
            modifier = Modifier.size(18.dp),
        )
    }
}

/** 主播单元：圆头像 + 名字 + 粉丝数 */
@Composable
private fun HostCell(hit: AlbumHit, onClick: () -> Unit) {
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

private val CARD_COLORS = listOf(
    listOf(Color(0xFF141013), Color(0xFF201A1C)),
    listOf(Color(0xFF17120F), Color(0xFF241C17)),
    listOf(Color(0xFF101418), Color(0xFF181F24)),
    listOf(Color(0xFF121612), Color(0xFF1B211A)),
    listOf(Color(0xFF15121A), Color(0xFF1D1824)),
    listOf(Color(0xFF191010), Color(0xFF251818)),
)

private val CARD_ICONS = listOf(
    Icons.Rounded.MusicNote,
    Icons.Rounded.GraphicEq,
    Icons.Rounded.Nightlight,
    Icons.Rounded.Mic,
    Icons.Rounded.SentimentSatisfied,
    Icons.Rounded.QueueMusic,
)

private data class RecommendItem(
    val title: String,
    val subtitle: String,
    val keyword: String,
    val colors: List<Color>,
    val icon: ImageVector,
    val artist: Boolean = false,
    val coverUrl: String? = null,
)

@Composable
private fun RecommendCard(card: RecommendItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .height(124.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(card.colors))
            .clickable(onClick = onClick),
    ) {
        if (!card.coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = card.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.42f,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Icon(
            imageVector = card.icon,
            contentDescription = null,
            tint = Palette.Amber.copy(alpha = 0.22f),
            modifier = Modifier.align(Alignment.TopEnd).padding(end = 10.dp, top = 8.dp).size(34.dp),
        )
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 12.dp, vertical = 12.dp)) {
            Text(
                text = card.title,
                fontSize = 19.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = card.subtitle,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = Color.White.copy(alpha = 0.66f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HistoryCard(song: Song, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .width(112.dp)
            .height(148.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = song.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.22f), Color.Black.copy(alpha = 0.86f))
                )
            )
        )
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 10.dp)) {
            Text(
                text = song.title,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = song.artist,
                fontSize = 10.sp,
                color = Color.White.copy(alpha = 0.66f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatCount(n: Long): String = when {
    n >= 100_000_000 -> String.format(Locale.US, "%.1f亿", n / 100_000_000.0)
    n >= 10_000 -> String.format(Locale.US, "%.1f万", n / 10_000.0)
    else -> n.toString()
}

private fun formatMvDuration(ms: Long): String {
    val total = (ms / 1000).toInt()
    val m = total / 60
    val s = total % 60
    return "%d:%02d".format(m, s)
}
