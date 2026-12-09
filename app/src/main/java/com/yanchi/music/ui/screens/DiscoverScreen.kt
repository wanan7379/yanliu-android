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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SentimentSatisfied
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import com.yanchi.music.ui.theme.Palette
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.SourceRegistry

/**
 * 发现页，对齐汽水移动版「发现」：
 * 顶部一条搜索胶囊 → 「为你推荐，每天来点新模式」 → 两列大卡片（艺人 / 场景）→ 最近播放。
 * 卡片点下去就是拿着标题去搜，不做假入口。
 */
@Composable
fun DiscoverScreen(
    history: List<Song>,
    onOpenSearch: () -> Unit,
    onPickWord: (String) -> Unit,
    onPlay: (Song) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 不摆默认卡片了：没有真实数据就先给加载态，两小时缓存过期自动重拉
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

    @OptIn(ExperimentalMaterial3Api::class)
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
                    failed = if (cards.isEmpty()) "推荐没拉下来，检查网络或音源登录态" else "刷新失败，仍显示上次的推荐"
                } else {
                    com.yanchi.music.data.discover.HotRecommend.save(context, live)
                    applyLive(live)
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        // 底部导航是浮在内容上的胶囊，不预留出这一块，最后一行卡会被压在下面
        contentPadding = PaddingValues(bottom = 92.dp),
    ) {
        item {
            Spacer(Modifier.height(6.dp))
            // 只作为入口，不在这里输入；点一下进搜索页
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
        }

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

        // 双列卡片：奇数行左侧多一张，用两两成行的 Row 摆。
        // 分类来自网易云 hottags 的真实热门标签 + 各标签下最热歌单，不写死。
        // 没有数据时不摆假卡：加载中转圈，失败给一句人话 + 下拉提示。
        if (cards.isEmpty()) {
            item {
                Box(
                    Modifier.fillMaxWidth().height(180.dp),
                    contentAlignment = Alignment.Center,
                ) {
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
                            Text(
                                "下拉刷新一次",
                                fontSize = 12.sp,
                                color = Palette.Amber,
                            )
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
    /** 艺人卡顶部顶一个圆形头像位 */
    val artist: Boolean = false,
    /** 真实歌单封面；有就铺底，没有就用纯渐变 */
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
        // 有真实封面就铺一层压暗底图，比纯色渐变有信息量；压到 0.42 保证白字可读
        if (!card.coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = card.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.42f,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // 装饰图标放右上角：卡片底部是标题和描述，58dp 的大图标压在上面等于糊字
        Icon(
            imageVector = card.icon,
            contentDescription = null,
            tint = Palette.Amber.copy(alpha = 0.22f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 10.dp, top = 8.dp)
                .size(34.dp),
        )
        if (card.artist) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 12.dp, top = 12.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = card.title.take(1),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                )
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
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
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.22f),
                            Color.Black.copy(alpha = 0.86f),
                        )
                    )
                )
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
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
