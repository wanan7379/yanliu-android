package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.discover.SourceIssue
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.SpaceUser
import com.yanchi.music.data.social.AuthorHub
import com.yanchi.music.data.social.AuthorKey
import com.yanchi.music.ui.theme.Palette
import kotlinx.coroutines.delay

/**
 * UP 主主页。
 *
 * 数据全部从 `AuthorHub`（作者数据中间层）拿：B 站按 mid、抖音按 sec_uid，中间层统一成
 * `AuthorSpace`。页面不认识任何具体源，也不自己处理风控 —— 拿不到就如实显示失败原因 + 重试。
 */
@Composable
fun AuthorSpaceScreen(
    mid: Long,
    name: String,
    /** 抖音主页：给 sec_uid 就走抖音那套（`DouyinSocial.profile/posts`），mid 忽略 */
    douyinSecUid: String? = null,
    onBack: () -> Unit,
    onOpenMv: (MvItem) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // 这里不用自己翻注册表：B 站按 mid、抖音按 sec_uid，都由 AuthorHub 分派。
    // 源被关掉 / 视频主力换成别的站，由中间层去问注册表，这里不用跟着改。
    val dy = douyinSecUid?.takeIf { it.isNotBlank() }
    val authorKey: AuthorKey = if (dy != null) AuthorKey.Douyin(dy, name) else AuthorKey.Bili(mid, name)
    val key = authorKey.cacheId
    var user by remember(key) { mutableStateOf<SpaceUser?>(null) }
    var videos by remember(key) { mutableStateOf<List<MvItem>>(emptyList()) }
    var loading by remember(key) { mutableStateOf(true) }
    /** 中间层给的结构化失败（label + detail），界面不解析字符串 */
    var issues by remember(key) { mutableStateOf<List<SourceIssue>>(emptyList()) }
    var page by remember(key) { mutableIntStateOf(0) }
    /** 空间接口族的风控冷却剩余秒数：>0 时界面倒计时，到 0 自动重试一次 */
    var coolLeft by remember(key) { mutableIntStateOf(0) }
    /** 自动重试只做一次：冷却里连点只会把 20s 叠成 40s、80s */
    var autoRetried by remember(key) { mutableStateOf(false) }
    // 续页：B 站用页码、抖音用游标；「还有没有下一页」由中间层算好
    var hasMore by remember(key) { mutableStateOf(false) }
    var cursor by remember(key) { mutableLongStateOf(0L) }
    /** 这个作者一共多少投稿（中间层给的；抖音接口没给就是 null，界面回退成「已加载 N+」） */
    var total by remember(key) { mutableStateOf<Long?>(null) }
    var loadingMore by remember(key) { mutableStateOf(false) }
    /** 续页失败（空态行 + 「再来一次」）；null = 没失败 */
    var moreIssue by remember(key) { mutableStateOf<SourceIssue?>(null) }
    /** 用户点「再来一次」：光改这个值就能让续页 effect 重跑 */
    var moreTick by remember(key) { mutableIntStateOf(0) }
    var reloadTick by remember(mid) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    LaunchedEffect(key, reloadTick) {
        loading = true
        issues = emptyList()
        // reloadTick > 0 = 用户点重试 / 冷却到点自动重试：绕过中间层缓存，但站点冷却仍然尊重
        val space = AuthorHub.open(authorKey, force = reloadTick > 0)
        // 成功才覆盖：一次失败不能把上次读到的昵称/粉丝清掉（真机上就是「一会儿有一会儿没有」）
        space.user?.let { user = it }
        space.posts?.let {
            videos = it
            page = 0
            cursor = space.nextCursor
        }
        space.total?.let { total = it }
        if (space.posts != null || space.nextCursor != 0L) {
            hasMore = space.hasMore
            if (space.nextCursor != 0L) cursor = space.nextCursor
        }
        loading = false
        // 向上取整：截断会让 19.6s 显示成 19s，倒计时到 0 时真实还剩最多 999ms，
        // 而 HostGate.await 会把不足 1s 的剩余报成「还剩 1s」直接抛错，自动重试就白丢了。
        coolLeft = ((space.coolLeftMs + 999L) / 1000L).toInt()
        issues = space.issues
        YLog.i(
            "space",
            "$key 版面：资料=${if (space.user != null) "读到" else "空"} 投稿=${space.posts?.size ?: "空"} " +
                "hasMore=$hasMore 缓存=${space.fromCache} 冷却剩 ${coolLeft}s 问题=${issues.size}",
        )
    }

    // 风控冷却倒计时：每秒减一，到 0 自动重试一次（只要一次；每次重试都会给该族再加一次 strike）。
    // reloadTick 也进 key：重试后再踩 412 会拿到一个新的剩余秒数，倒计时要跟着重新起跑。
    LaunchedEffect(key, reloadTick, coolLeft > 0) {
        if (coolLeft <= 0) return@LaunchedEffect
        while (coolLeft > 0) {
            delay(1000)
            coolLeft -= 1
        }
        if (!autoRetried && !loading && (issues.isNotEmpty() || videos.isEmpty())) {
            autoRetried = true
            // 再等 400ms 才真重试：倒计时按秒走，秒边界和真冷却到期之间总有一点余量，
            // 撞上去又是一条「风控冷却中，还剩 1s」，白耗掉这唯一一次自动重试。
            delay(400)
            YLog.i("space", "风控冷却结束，自动重试一次 mid=$mid")
            reloadTick++
        }
    }

    /**
     * 续一页。滚动到底和「再来一次」按钮共用这一段，别写两遍。
     * 失败要说出来：静默停住看起来像「这个 UP 就这么多作品」。
     */
    suspend fun pullNextPage() {
        if (videos.isEmpty() || loading || loadingMore) return
        if (!hasMore) {
            YLog.i("space", "滚到底但 hasMore=false，不续页（已加载 ${videos.size} 条）")
            return
        }
        loadingMore = true
        val next = page + 1
        val space = AuthorHub.more(authorKey, next, cursor)
        val more = space.posts.orEmpty()
        if (more.isNotEmpty()) {
            videos = videos + more
            page = next
            hasMore = space.hasMore
            space.total?.let { total = it }
            if (space.nextCursor != 0L) cursor = space.nextCursor
            moreIssue = null
            YLog.i("space", "$key 投稿第 ${next + 1} 页 +${more.size}，已加载 ${videos.size}/${total ?: "?"}")
        } else {
            moreIssue = space.issues.firstOrNull()
                // 是谁给的由中间层（AuthorHub）说，界面不再拿「有没有 secUid」猜源
                ?: SourceIssue(
                    space.sourceId,
                    SourceRegistry.label(space.sourceId),
                    "没有更多",
                    "没有下一页了",
                )
            hasMore = false
            YLog.w("space", "$key 投稿第 ${next + 1} 页没读到：${moreIssue?.detail}")
        }
        loadingMore = false
    }

    // 滚到接近底部就续一页。
    //
    // 必须用 snapshotFlow 盯滚动位置：LaunchedEffect 只在 key 变化时重跑，而用户滚动不改 key，
    // 所以里面读一次 `listState.layoutInfo` 只在首屏刚铺好时评估一次（那时才 7 个 item 可见、
    // 离底还远），之后就再也不看 —— 首屏 ≥ 20 条且一屏装不下时，续页永远不会被触发。
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            last to info.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (last, totalCount) ->
                if (last < 0 || totalCount <= 0) return@collect
                if (last < totalCount - 3) return@collect
                if (moreIssue != null) return@collect   // 等用户点「再来一次」，别自己空转
                pullNextPage()
            }
    }

    // 「再来一次」：清掉上次的失败原因，直接再拉一页（不用等用户再滑一次）
    LaunchedEffect(moreTick) {
        if (moreTick == 0) return@LaunchedEffect
        moreIssue = null
        pullNextPage()
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = (user?.name ?: name).ifBlank { "UP 主主页" },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    // 这里是**总数**（B 站 data.page.count），不是「已加载几条」：
                    // 抖音接口不给总数，才回退成「已加载 N+」。
                    // 读到资料后副标题换成「粉丝 · 投稿」（B 站主页也是这两个数），
                    // mid / sec_uid 只在没资料时当身份标识露出来，不再常驻标题下面。
                    text = when {
                        user != null -> buildString {
                            append("粉丝 ").append(fmt(user!!.follower))
                            append(" · 投稿 ").append(total ?: "${videos.size}+")
                        }
                        dy != null -> "抖音 ${dy.take(14)}… · 投稿 ${total ?: "${videos.size}+"}"
                        else -> "mid $mid · 投稿 ${total ?: "${videos.size}+"}"
                    },
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            // 手点重载：解除「只自动重试一次」的封印，允许再来一轮
            IconButton(
                onClick = {
                    // 打一行日志：区分是手点重载还是 effect 自己重跑
                    YLog.i("space", "手点重载 mid=$mid（冷却剩 ${coolLeft}s）")
                    autoRetried = false
                    reloadTick++
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    Icons.Rounded.Refresh,
                    contentDescription = "重载",
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Box(Modifier.fillMaxSize()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                item {
                    Header(user, mid, name, dy != null, videos.size, total)
                }
                if (loading) {
                    item {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator(Modifier.size(22.dp), color = Palette.Amber, strokeWidth = 2.dp)
                            // 抖音主页要开页面现签（实测首拉 5 秒，复用页也可能十几秒），
                            // 只放一个圈用户看到的就是「一直转圈、什么都没发生」。
                            if (dy != null) {
                                Text(
                                    "抖音主页要借浏览器内核现算一次签名，通常 5–15 秒",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 10.dp),
                                )
                            }
                        }
                    }
                }
                val showIssue = issues.isNotEmpty() || coolLeft > 0
                if (showIssue) {
                    item {
                        // 卡片而不是干巴巴几行字：风控是这个页面最常见的失败，得让人一眼看懂
                        // 「是被站方限流了、等多久、还能做什么」，而不是一屏灰字
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            if (coolLeft > 0) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "B 站风控中",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onBackground,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "${coolLeft} 秒后自动重试",
                                        fontSize = 12.sp,
                                        color = Palette.Amber,
                                    )
                                }
                                Text(
                                    "风控是按身份算的：这段时间别连续点重试，越点越久",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                            issues.forEach { issue ->
                                Text(
                                    "${issue.displayName} · ${issue.label}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    issue.detail,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                            Text(
                                if (coolLeft > 0) "立即重试（会延长冷却）" else "重试",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Palette.Amber.copy(alpha = 0.22f))
                                    .clickable { autoRetried = false; reloadTick++ }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
                items(videos.distinctBy { it.sourceId + ":" + it.id }, key = { it.sourceId + ":" + it.id }) { mv ->
                    VideoRow(mv) { onOpenMv(mv) }
                }
                if (loadingMore) {
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 14.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = Palette.Amber, strokeWidth = 2.dp)
                        }
                    }
                }
                moreIssue?.let { issue ->
                    item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(
                                "${issue.displayName} · ${issue.label}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(issue.detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "再来一次",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Palette.Amber,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        moreIssue = null
                                        moreTick++
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp).navigationBarsPadding()) }
            }
        }
    }
}

/**
 * 作者资料头（B 站主页那一块）：大头像 + 昵称 + 三个数字（粉丝 / 关注 / 投稿）+ 签名。
 *
 * 0.28.1 重排：头像 54→64、昵称提到 16sp；粉丝/关注原来是「粉丝 X · 关注 Y」一行挤在昵称下，
 * 现在和投稿数一起排成三个数字 —— 主页第一眼要回答「这是谁、多大规模」，一行字读不出来。
 */
@Composable
private fun Header(
    user: SpaceUser?,
    mid: Long,
    fallbackName: String,
    isDouyin: Boolean = false,
    posts: Int = 0,
    postsTotal: Long? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        AsyncImage(
            model = user?.face,
            contentDescription = null,
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(32.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            error = null,
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = (user?.name ?: fallbackName).ifBlank { "UP 主" },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (user != null) {
                Row(
                    Modifier.padding(top = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    StatCell("粉丝", fmt(user.follower))
                    StatCell("关注", fmt(user.following))
                    StatCell("投稿", postsTotal?.let { fmt(it) } ?: "${posts}+")
                }
            }
            val sign = user?.sign
            if (!sign.isNullOrBlank()) {
                Text(
                    text = sign,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            } else if (user == null) {
                Text(
                    if (isDouyin) "账号信息没读到" else "账号信息没读到（mid $mid）",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** 主页头里的一格数字：数字在上、标签在下（B 站同款，比「粉丝 X · 关注 Y」好读） */
@Composable
private fun StatCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = label,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun VideoRow(mv: MvItem, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
    ) {
        Box(
            Modifier
                .width(124.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF1B1B1E)),
        ) {
            AsyncImage(
                model = mv.coverUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                error = null,
            )
            Text(
                text = fmtDuration(mv.durationMs),
                fontSize = 9.sp,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0x99000000))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = mv.title,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${fmt(mv.playCount)} 播放",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun fmt(n: Long): String = when {
    n >= 100_000_000L -> "%.1f亿".format(n / 100_000_000.0)
    n >= 10_000L -> "%.1f万".format(n / 10_000.0)
    else -> n.toString()
}

private fun fmtDuration(ms: Long): String {
    if (ms <= 0L) return "—"
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
