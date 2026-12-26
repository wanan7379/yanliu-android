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
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.SpaceUser
import com.yanchi.music.data.source.bilibili.BilibiliSource
import com.yanchi.music.ui.theme.Palette

/**
 * UP 主主页（0.18.6 起走真接口，不再是 WebView）。
 *
 * 上一版是 WebView 打开 `space.bilibili.com/{mid}`：一个页面几十个请求、几百 KB 脚本，
 * 在 WebView 83 内核的机器上基本是白屏（而且等于把「查数据」这件事外包给网页）。
 * 现在只打两个接口：
 *  - `x/space/wbi/acc/info` → 头像 / 昵称 / 签名 / 粉丝数
 *  - `x/space/wbi/arc/search` → 投稿列表（封面 / 标题 / 播放量 / 时长）
 * 两个都要 wbi 签名（见 `Wbi`），拿不到就如实显示失败原因 + 重试，不编数据。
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
    // 以前这里 `BilibiliSource()` 直接 new：绕过注册表、绕过「内容源」开关，也绕过「视频主力源」。
    // 用户把 B 站关掉、或把视频主力换成别的站，点进 UP 主页照样在请求 B 站——开关等于没关。
    val src = remember {
        (com.yanchi.music.data.source.SourceRegistry.primary(com.yanchi.music.core.source.SourceSlot.VIDEO)
            as? BilibiliSource)
            ?: (com.yanchi.music.data.source.SourceRegistry.enabled(com.yanchi.music.data.source.MediaKind.VIDEO)
                .firstOrNull { it is BilibiliSource } as? BilibiliSource)
    }
    val dy = douyinSecUid?.takeIf { it.isNotBlank() }
    val key = dy ?: mid.toString()
    var user by remember(key) { mutableStateOf<SpaceUser?>(null) }
    var videos by remember(key) { mutableStateOf<List<MvItem>>(emptyList()) }
    var loading by remember(key) { mutableStateOf(true) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    var page by remember(key) { mutableIntStateOf(0) }
    // 抖音投稿翻页用的游标与「还有没有下一页」：游标只有抖音侧用得上
    var dyNextCursor by remember(key) { mutableLongStateOf(0L) }
    var dyHasMore by remember(key) { mutableStateOf(false) }
    var loadingMore by remember(key) { mutableStateOf(false) }
    var reloadTick by remember(mid) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    LaunchedEffect(key, reloadTick) {
        loading = true
        error = null
        if (dy != null) {
            // 抖音：资料与投稿都要页面签名的 URL（见 DouyinSocial），两条各截一次
            val ds = com.yanchi.music.data.source.douyin.DouyinSocial
            val u = runCatching { ds.profile(dy) }.getOrNull()
            val v = runCatching { ds.posts(dy) }.getOrNull()
            user = u
            videos = v?.items.orEmpty()
            dyNextCursor = v?.nextCursor ?: 0L
            dyHasMore = v?.hasMore ?: false
            page = 0
            loading = false
            if (u == null && videos.isEmpty()) {
                error = "抖音主页没读到：签名 URL 没截到（WebView 没跑起来或风控）"
                YLog.w("space", "douyin sec_uid=$dy 资料与投稿都为空")
            } else if (u == null) {
                error = "抖音资料没读到（投稿 ${videos.size} 条已在下面）"
            } else if (videos.isEmpty()) {
                // 资料读到了、投稿是空：多说明一句到底是有 0 条作品，还是签名没截到
                error = "抖音主页读到了，但投稿一条都没返回（可能确实 0 作品，也可能那条签名没截到，详见运行日志）"
            }
            return@LaunchedEffect
        }
        if (src == null) {
            loading = false
            error = "B 站在「内容源」里被关掉了，UP 主页取不到数据"
            YLog.w("space", "mid=$mid 视频源不可用（B 站被关或没注册）")
            return@LaunchedEffect
        }
        val u = runCatching { src.spaceUser(mid) }.getOrNull()
        val v = runCatching { src.spaceVideos(mid, 0, 20) }.getOrNull().orEmpty()
        user = u
        videos = v
        page = 0
        loading = false
        if (u == null && v.isEmpty()) {
            error = "空间接口没返回内容（B 站对未登录/异常 IP 会回 -352 或 -412，具体码在日志里）"
            YLog.w("space", "mid=$mid 账号信息与投稿都为空")
        }
    }

    // 滚到接近底部就续一页；接口失败不自动狂重试，只把 loadingMore 关掉
    LaunchedEffect(listState, page, videos.size) {
        if (videos.isEmpty() || loadingMore || loading) return@LaunchedEffect
        val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        val nearBottom = last >= listState.layoutInfo.totalItemsCount - 3
        if (dy != null) {
            // 抖音：第 2 页起靠作者页自己滚出 max_cursor 那条请求（改 query 会 403），
            // 所以这里会开一次页面；拿不到就停住，别空转
            if (!dyHasMore || !nearBottom) return@LaunchedEffect
            loadingMore = true
            val ds = com.yanchi.music.data.source.douyin.DouyinSocial
            val more = runCatching { ds.posts(dy, dyNextCursor) }.getOrNull()
            if (more != null && more.items.isNotEmpty()) {
                videos = videos + more.items
                dyNextCursor = more.nextCursor
                dyHasMore = more.hasMore
                page = page + 1
            } else {
                dyHasMore = false
                YLog.w("space", "投稿第 ${page + 2} 页没拿到（cursor=$dyNextCursor），停住")
            }
            loadingMore = false
            return@LaunchedEffect
        }
        if (!nearBottom) return@LaunchedEffect
        loadingMore = true
        val next = page + 1
        val more = if (src == null) emptyList()
        else runCatching { src.spaceVideos(mid, next, 20) }.getOrNull().orEmpty()
        if (more.isNotEmpty()) {
            videos = videos + more
            page = next
        }
        loadingMore = false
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
                    text = if (dy != null) "抖音 ${dy.take(14)}… · 投稿 ${videos.size}"
                    else "mid $mid · 投稿 ${videos.size}${if (page > 0) "+" else ""}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            IconButton(onClick = { reloadTick++ }, modifier = Modifier.size(36.dp)) {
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
                    Header(user, mid, name, dy != null)
                }
                if (loading) {
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 32.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(Modifier.size(22.dp), color = Palette.Amber, strokeWidth = 2.dp)
                        }
                    }
                }
                error?.let { msg ->
                    item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp)) {
                            Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "重试",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Palette.Amber,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { reloadTick++ }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                items(videos, key = { it.id }) { mv ->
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
                item { Spacer(Modifier.height(12.dp).navigationBarsPadding()) }
            }
        }
    }
}

@Composable
private fun Header(user: SpaceUser?, mid: Long, fallbackName: String, isDouyin: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        AsyncImage(
            model = user?.face,
            contentDescription = null,
            modifier = Modifier.size(54.dp).clip(RoundedCornerShape(27.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            error = null,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = (user?.name ?: fallbackName).ifBlank { "UP 主" },
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (user != null) {
                Text(
                    text = "粉丝 ${fmt(user.follower)} · 关注 ${fmt(user.following)}",
                    fontSize = 11.sp,
                    color = Palette.Amber,
                )
            }
            if (!user?.sign.isNullOrBlank()) {
                Text(
                    text = user!!.sign,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            } else if (user == null) {
                Text(
                    if (isDouyin) "账号信息没读到" else "账号信息没读到（mid $mid）",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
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
