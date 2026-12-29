package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.PrimarySource
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.live.LiveHub
import com.yanchi.music.data.source.LiveSort
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveSecond
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 直播页。布局照 B 站直播首页：双列卡片，封面左下角人气、右下角「看过」，
 * 卡片下方一行主播头像 + 昵称（+ 分区当副标题），点开进直播间。
 *
 * 它只读 `UiState` 里那几个 live 字段，**不知道底下是哪个源**
 * （念澄 2026-12-27：所有内容源都要经过中间层读）。以后接虎牙/斗鱼，
 * 这个文件一行都不用改 —— 新源注册进 `SourceRegistry.registerLive` 就自动混进来。
 */
@Composable
fun LiveScreen(
    rooms: List<LiveRoom>,
    loading: Boolean,
    refreshing: Boolean,
    query: String,
    error: String?,
    hasMore: Boolean,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onSearch: (String) -> Unit,
    onClearSearch: () -> Unit,
    onOpen: (LiveRoom) -> Unit,
    /** 分区树（一级 + 二级摊平）。界面只按 parentId 认父子，不认是哪个站 */
    areas: List<LiveArea> = emptyList(),
    /** 选中的一级分区 id（空 = 全站推荐） */
    parent: String = "",
    /** 选中的二级分区 id（空 = 这个一级下的全部） */
    area: String = "",
    /** 分区排序（LiveSort.HOT / LiveSort.LATEST） */
    sort: String = LiveSort.HOT,
    /** 本页真给了数据的源（Feed.answered），「本页来源」概览按它排 */
    answered: List<String> = emptyList(),
    onSelectParent: (String) -> Unit = {},
    onSelectArea: (String) -> Unit = {},
    onSelectSort: (String) -> Unit = {},
    /** 「我关注的」本地列表（不依赖站点也要能显示） */
    followed: List<LiveRoom> = emptyList(),
    /** 当前选中的是「关注」分组 */
    followSelected: Boolean = false,
    onSelectFollow: () -> Unit = {},
    /** 当前直播主力源 id（`PrimarySource.of(SourceSlot.LIVE)`）；空 = 还没读到 */
    primaryId: String = "",
    /** 页内切主力源：换完要重拉分区树、列表回第 0 页 */
    onSwitchPrimary: (String) -> Unit = {},
    /** 进页面核对一次「这棵分区树还是不是当前主力源拉的」 */
    onEnsurePrimary: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var input by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var overviewOpen by remember { mutableStateOf(false) }
    var primaryOpen by remember { mutableStateOf(false) }
    // 内容源页改过直播主力源、回到这里时分区树还挂着上一家的：交给编排层判定并重拉
    LaunchedEffect(primaryId) { onEnsurePrimary(primaryId) }
    if (primaryOpen) {
        // 跟内容源页是同一个弹框（`SlotPickerDialog` 里自己 set，再回调），
        // 选完这里只负责「变了才重拉」，不比 id 就直接喊换会把同一项也重刷一遍
        com.yanchi.music.ui.screens.sources.SlotPickerDialog(
            slot = SourceSlot.LIVE,
            tick = 0,
            onDismiss = { primaryOpen = false },
            onPicked = {
                primaryOpen = false
                val now = PrimarySource.of(SourceSlot.LIVE)
                if (now != primaryId) {
                    YLog.i("live", "页内切直播主力源 $primaryId -> $now")
                    onSwitchPrimary(now)
                }
            },
        )
    }
    val focus = LocalFocusManager.current
    val showingFollow = followSelected && query.isBlank()
    val shown = if (showingFollow) followed else rooms
    val sourceLine = remember(shown, answered) {
        val counts = LiveHub.sourceCounts(shown, answered)
        if (counts.isEmpty()) "" else "本页：" + counts.joinToString(" / ") {
            "${SourceRegistry.label(it.first).removeSuffix("直播")} ${it.second}"
        }
    }
    // 搜索态下返回键先关搜索，别直接退出 App（0.24.4 模拟器实测：按返回整个 App 退到桌面）
    BackHandler(enabled = searching) {
        searching = false
        input = ""
        focus.clearFocus()
    }
    val grid = rememberLazyGridState()

    // 触底续页。和 UP 主页那次是同一个坑：LaunchedEffect 只在 key 变时跑，
    // 所以必须用 snapshotFlow 盯滚动位置，否则滑到底永远不会再问一句。
    LaunchedEffect(grid) {
        snapshotFlow {
            val info = grid.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: -1) to info.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (last, total) ->
                if (last < 0 || total <= 0) return@collect
                if (last < total - 4) return@collect
                onLoadMore()
            }
    }

    Column(modifier.fillMaxSize()) {
        // ---- 顶栏：标题 + 搜索 ----
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("直播", color = MaterialTheme.colorScheme.onBackground, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            if (query.isNotBlank()) {
                Text(
                    "「$query」的结果",
                    color = Color(0xFF9AA0A6),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            IconButton(onClick = { searching = !searching }) {
                Icon(
                    if (searching) Icons.Rounded.Close else Icons.Rounded.Search,
                    contentDescription = "搜索直播间",
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onRefresh) {
                Text(if (showingFollow) "刷新" else "换一批", color = Color(0xFFFF8A3D), fontSize = 11.sp)
            }
        }

        // 本页来源概览（点开/收起，按当前列表实时统计）+ 主力源入口，同一排。
        // 主力源这半边**列表空也要在**：没数据的时候正是最该换一家试试的时候。
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    sourceLine.isEmpty() -> "本页来源 —"
                    overviewOpen -> "$sourceLine ▴"
                    else -> "本页来源 ▾"
                },
                color = if (overviewOpen) Color(0xFF9AA0A6) else Color(0xFF6F7278),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
                    .clickable(enabled = sourceLine.isNotEmpty()) {
                        overviewOpen = !overviewOpen
                        YLog.i("live", "来源概览 -> ${if (overviewOpen) "展开 $sourceLine" else "收起"}")
                    },
            )
            Spacer(Modifier.weight(1f))
            Text(
                "主力源 · " + (if (primaryId.isBlank()) "默认" else SourceRegistry.label(primaryId).removeSuffix("直播")) + " ▾",
                color = Color(0xFFFF8A3D),
                fontSize = 11.sp,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { primaryOpen = true }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        if (searching) {
            TextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("搜直播间 / 主播名", color = Color(0xFF6F7278), fontSize = 13.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    focus.clearFocus()
                    onSearch(input)
                    searching = false
                }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF1B1C21),
                    unfocusedContainerColor = Color(0xFF1B1C21),
                    focusedTextColor = Color(0xFFE8E8EA),
                    unfocusedTextColor = Color(0xFFE8E8EA),
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(12.dp)),
            )
            // 搜过什么：输入框还空着的时候给一排历史词，点一下直接搜。
            // 跟音乐搜索**同一份存储、不同 scope**（搜直播间 ≠ 搜歌名，串味比少写一个对象更糟）。
            val history = remember(searching, query, input) {
                if (searching && input.isBlank()) {
                    com.yanchi.music.data.local.SearchHistory.list(
                        com.yanchi.music.data.local.SearchHistory.LIVE
                    )
                } else {
                    emptyList()
                }
            }
            if (history.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                ) {
                    items(history.size) { i ->
                        val w = history[i]
                        AreaChip(w, false, small = true) {
                            input = w
                            focus.clearFocus()
                            onSearch(w)
                            searching = false
                        }
                    }
                }
            }
        }

        if (query.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (followSelected) "清空搜索回到关注" else "清空搜索回到推荐",
                    color = Color(0xFFFF8A3D), fontSize = 11.sp,
                    modifier = Modifier.clickable { input = ""; onClearSearch() },
                )
            }
        }

        // ---- 分区 chip：一级一排（关注 / 推荐 = 全站），点开一级再出一排二级 ----
        if (query.isBlank()) {
            val tops = remember(areas) { areas.filter { !it.isChild } }
            // 「推荐」态（parent 空）绝不能出第二排：父分区的 parentId 也是空/0，
            // 直接 filter 会把一级分区又列一遍（真机截图里推荐下面挂着「全部/网游/手游…」就是这个）。
            // 只有真点了某个一级分区，才出它的二级。
            val subs = remember(areas, parent, showingFollow) {
                if (showingFollow || parent.isEmpty()) emptyList() else areas.filter { it.parentId == parent }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                item { AreaChip("关注", showingFollow) { onSelectFollow() } }
                item { AreaChip("推荐", parent.isEmpty() && !showingFollow) { onSelectParent("") } }
                items(tops.size) { i ->
                    val a = tops[i]
                    AreaChip(a.name, !showingFollow && parent == a.id) { onSelectParent(a.id) }
                }
            }
            if (!showingFollow && subs.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                ) {
                    item { AreaChip("全部", area.isEmpty(), small = true) { onSelectArea("") } }
                    items(subs.size) { i ->
                        val a = subs[i]
                        // 同一个归并组里两个源常有同名二级（英雄联盟 B站/虎牙都有）：
                        // 只在真撞名时补站名，正常单源时 chip 还是干净的名字
                        val dup = subs.count { it.name == a.name } > 1
                        val text = if (dup) "${a.name}·${SourceRegistry.label(a.sourceId)}" else a.name
                        AreaChip(text, area == a.id, small = true) { onSelectArea(a.id) }
                    }
                }
            }
            // 分区排序：只在当前这组/分区真会问到支持排序的源时出现（目前 B 站），
            // 只有虎牙这类没探到排序参数的源不画假开关。
            if (!showingFollow && parent.isNotEmpty()) {
                val sorts = LiveHub.areaSorts(parent, area)
                if (sorts.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("排序", color = Color(0xFF6F7278), fontSize = 11.sp)
                        sorts.forEach { key ->
                            AreaChip(sortLabel(key), sort == key, small = true) { onSelectSort(key) }
                        }
                    }
                }
            }
            // 这一组分区只有部分源有时，说清是谁：不然「点完网游全是这两个站的，斗鱼怎么没有」
            // 看起来像漏接，其实是这个源压根没这条分类维度（虎牙有、斗鱼没有）
            val owners = if (!showingFollow && parent.isNotEmpty()) LiveHub.areaOwners(parent) else emptyList()
            val liveAll = SourceRegistry.lives()
            if (!showingFollow && parent.isNotEmpty() && owners.isNotEmpty() && owners.size < liveAll.size) {
                val missingIds = liveAll.map { it.id }.filter { it !in owners }
                val missing = missingIds.map { SourceRegistry.label(it) }
                // 主力源正好是没分区这张表的那家时点名 —— 否则用户会觉得「我切了主力源，怎么一个分区都没有」
                val primaryNote =
                    if (primaryId.isNotBlank() && primaryId in missingIds) {
                        "（直播主力源现在就是它，切到有分区的源才会出这条树）"
                    } else {
                        ""
                    }
                // 以前的说法是「这组分区只有 B站 / 虎牙直播 有，斗鱼 / 抖音 只在『推荐』里出」——
                // 一句开发者口吻的免责说明。同一个事实按用户的话说：这几个站没分这个类，去推荐里刷
                Text(
                    "${missing.joinToString("、")}没有这类分区，回「推荐」能看到它们的直播$primaryNote",
                    color = Color(0xFF6F7278), fontSize = 11.sp,
                    modifier = Modifier.padding(start = 16.dp, top = 6.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
        }

        when {
            shown.isEmpty() && (loading || refreshing) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color(0xFFFF6A1A), modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            }
            shown.isEmpty() && showingFollow -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error ?: "还没有关注的主播", color = Color(0xFF9AA0A6), fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("进直播间点右上角「关注」，开播时会在这里提示", color = Color(0xFF6F7278), fontSize = 11.sp)
                    Spacer(Modifier.height(10.dp))
                    Text("刷新", color = Color(0xFFFF8A3D), fontSize = 13.sp,
                        modifier = Modifier.clickable { onRefresh() })
                }
            }
            shown.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error ?: "现在没有直播间在播", color = Color(0xFF9AA0A6), fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    Text("换一批", color = Color(0xFFFF8A3D), fontSize = 13.sp,
                        modifier = Modifier.clickable { onRefresh() })
                }
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = grid,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(shown, key = { "${it.sourceId}:${it.id}" }) { room ->
                    LiveCard(room = room, onClick = { onOpen(room) })
                }
                if (loading && shown.isNotEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().height(60.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Color(0xFFFF6A1A), modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 卡片角标的「图标 + 数字」。
 *
 * 以前是 `👁 1.2万` / `✋ 3456` 两个 emoji：不同系统的 emoji 长得不一样（vivo 和原生 Android
 * 差得挺远），压在封面上的 10sp 又小，两个字形糊成一团还各自偏一边。矢量图标至少形状稳定。
 * 语义也照 B 站本来那意思：左边是「在看人数」，右边是「累计看过」。
 */
@Composable
private fun CardStat(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(11.dp))
        Spacer(Modifier.width(3.dp))
        Text(text, color = color, fontSize = 10.sp, maxLines = 1)
    }
}

@Composable
private fun LiveCard(room: LiveRoom, onClick: () -> Unit) {
    // 封面 16:10，比视频卡更方一点：直播首页就是这个比例，太宽封面上的人和画都糊
    Column(Modifier.clickable(onClick = onClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1B1C21)),
        ) {
            AsyncImage(
                model = room.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // 底部压一层黑：两个数字直接压在画上，不压就看不清
            Box(
                Modifier.fillMaxWidth().height(26.dp).align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))),
            )
            // 两个格都是「站方真给了才画」：以前没数据就画一个 —，一排卡看过去像坏了。
            // 留白至少还能看出「这家没有这个数」。
            if (room.online > 0L) {
                CardStat(
                    Icons.Rounded.Visibility, compact(room.online), Color.White,
                    Modifier.align(Alignment.BottomStart).padding(start = 6.dp, bottom = 5.dp),
                )
            }
            val secondIcon = when (room.secondKind) {
                LiveSecond.WATCHED -> Icons.Rounded.Groups
                LiveSecond.ACTIVITY -> Icons.Rounded.LocalFireDepartment
                LiveSecond.LIKE -> Icons.Rounded.Favorite
                LiveSecond.NONE -> null
            }
            if (secondIcon != null && room.second > 0L) {
                CardStat(
                    secondIcon, compact(room.second), Color(0xFFD6D6DA),
                    Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 5.dp),
                )
            }
            val badge = when (room.liveStatus) {
                LiveRoom.STATUS_OFF -> "未开播" to Color(0xFFD6D6DA)
                LiveRoom.STATUS_ROUND -> "轮播" to Color(0xFFFFB48A)
                else -> null
            }
            if (badge != null) {
                Text(
                    badge.first,
                    color = badge.second, fontSize = 9.sp,
                    modifier = Modifier.align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            if (room.area.isNotBlank()) {
                Text(
                    room.area,
                    color = Color.White, fontSize = 9.sp,
                    modifier = Modifier.align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x99000000))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(22.dp).clip(CircleShape).background(Color(0xFF26262B)),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = room.avatar,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(22.dp).clip(CircleShape),
                )
            }
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    // 三个源混在一列里时必须标站名：虎牙「人气」和 B 站「online」不是一个口径，
                    // 不标就等着被当成同一个数看。分区名没有就退回主播名。
                    buildString {
                        val site = com.yanchi.music.data.source.SourceRegistry.live(room.sourceId)?.liveName
                        if (!site.isNullOrBlank()) append(site).append(" · ")
                        append(if (room.area.isNotBlank()) room.area else room.anchor)
                    },
                    color = Color(0xFF9AA0A6), fontSize = 10.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    room.title,
                    color = Color(0xFFE8E8EA), fontSize = 12.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    room.anchor,
                    color = Color(0xFF6F7278), fontSize = 10.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 125000 → 12.5万。和 B 站卡片一个口径，别把 6 位数原样怼在封面上 */
private fun compact(n: Long): String = when {
    n >= 100_000_000L -> "${(n / 10_000_000L) / 10.0}亿"
    n >= 10_000L -> "${(n / 1_000L) / 10.0}万"
    n <= 0L -> "—"
    else -> n.toString()
}

/** 排序键 → 界面短名；界面只认契约里的两个键，其它兜底人气 */
private fun sortLabel(key: String): String = when (key) {
    LiveSort.LATEST -> "最新"
    else -> "人气"
}

/**
 * 分区 chip。一级字号 12、二级 11 且更矮：两排并排时看着不打架。
 * 选中 = 橙底黑字，未选 = 深灰底浅字（和内容源页的 chip 同一套，别自成一家）。
 */
@Composable
private fun AreaChip(text: String, selected: Boolean, small: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(if (small) 8.dp else 10.dp))
            .background(if (selected) Color(0xFFFF6A1A) else Color(0xFF1B1C21))
            .clickable(onClick = onClick)
            .padding(horizontal = if (small) 10.dp else 12.dp, vertical = if (small) 5.dp else 6.dp),
    ) {
        Text(
            text,
            color = if (selected) Color(0xFF101014) else Color(0xFFB9BEC6),
            fontSize = if (small) 11.sp else 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}
