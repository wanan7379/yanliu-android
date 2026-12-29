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
import com.yanchi.music.data.model.Shelf
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.DiscoverTab
import com.yanchi.music.ui.components.PaidBadge
import com.yanchi.music.ui.theme.Palette
import kotlinx.coroutines.launch
import com.yanchi.music.ui.format.formatCount
import com.yanchi.music.ui.format.formatMvDuration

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
    bookModules: List<Shelf> = emptyList(),
    hosts: List<AlbumHit> = emptyList(),
    radios: List<AlbumHit> = emptyList(),
    radioRegions: List<Pair<String, String>> = emptyList(),
    radioRegion: String = "hot",
    tabLoading: Boolean = false,
    tabHasMore: Boolean = true,
    tabError: String? = null,
    onLoadMore: () -> Unit = {},
    onTab: (DiscoverTab) -> Unit = {},
    onMvCat: (String) -> Unit = {},
    onBookCat: (String) -> Unit = {},
    onRadioRegion: (String) -> Unit = {},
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
        com.yanchi.music.core.log.YLog.i("discover", "进入推荐栏，先看缓存")
        com.yanchi.music.data.discover.HotRecommend.cached(context)?.let {
            com.yanchi.music.core.log.YLog.i("discover", "缓存命中 ${it.size} 张卡")
            applyLive(it)
            return@LaunchedEffect
        }
        loading = true
        val live = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.yanchi.music.data.discover.HotRecommend.load()
        }
        com.yanchi.music.core.log.YLog.i("discover", "推荐 live=${live?.size ?: -1}")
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
    LaunchedEffect(nearBottom) { if (nearBottom) onLoadMore() }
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
                            DiscoverTab.RECOMMEND -> Unit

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
                                bookModules.forEach { shelf ->
                                    val name = shelf.title
                                    val list = shelf.items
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
                                        // 「热门」原来是写死的 `"hot"`，而 `/radiopage/list/hot` 实测回 Not Found，
                                        // 点它永远是空屏。真地区表第一项就是「网络台」，由源给，不再自造一个假分类
                                        options = radioRegions,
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
                                    text = "${SourceRegistry.enabledSongSources().size} 个源一起搜 · 拿不到直链自动跨源找同款",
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

                        }
                    }
                }
            

            if (showToTop) {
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


/** 一横排可点选的分类 chips */