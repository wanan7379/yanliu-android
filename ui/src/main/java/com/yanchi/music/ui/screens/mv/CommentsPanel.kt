package com.yanchi.music.ui.screens.mv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.SentimentSatisfied
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.yanchi.music.data.social.insertEmote
import com.yanchi.music.data.model.VideoComment
import com.yanchi.music.ui.text.EmotePicker
import com.yanchi.music.ui.text.EmoteText
import com.yanchi.music.ui.theme.Palette
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
/**
 * 评论面板。
 *
 * 现在只有 B 站能免登录读；抖音那条在 [error] 里如实写「要 a_bogus 现签」，
 * 不塞假评论。表情码按 [platform] 翻译成 Unicode，B 站的 `[doge]`、抖音的 `[捂脸]` 都认。
 */
@Composable
fun CommentsPanel(
    /** 横屏走右侧抽屉 */
    side: Boolean = false,
    comments: List<VideoComment>,
    loading: Boolean,
    /** loading 时的一句交代（要开页面现签的源才会给）；null = 只显示圈 */
    waitHint: String? = null,
    error: String?,
    count: Int,
    platform: String,
    onClose: () -> Unit,
    /** 读失败时点一下重来（现签源的失败大多是签名页被占，隔一会儿就能出）；null = 不给按钮 */
    onRetry: (() -> Unit)? = null,
    moreLoading: Boolean = false,
    hasMore: Boolean = false,
    replies: Map<String, List<VideoComment>> = emptyMap(),
    repliesLoading: Set<String> = emptySet(),
    /** 表情包缓存版本：变了就把「码 → 图」重算一次（先用远端，下到本地后自动换成本地文件） */
    emoteRev: Int = 0,
    onLoadMore: () -> Unit = {},
    onLoadReplies: (VideoComment) -> Unit = {},
    onCollapseReplies: (VideoComment) -> Unit = {},
    /** 点头像/昵称进作者主页（B 站用 mid，抖音用 sec_uid） */
    onOpenUser: (VideoComment) -> Unit = {},
    /** 这个源能不能写（发评/回复/点赞）。不能写就把输入框灰掉，别让人写完才失败 */
    canWrite: Boolean = false,
    /** 发评论能不能带图（源的 canPostImages）：不能带就不摆那个图片按钮 */
    canPostImages: Boolean = false,
    /** 这批评论属于哪条视频：切条时把没发出去的草稿图清掉，别串到下一条 */
    ownerKey: String = "",
    /** 正在发（发送按钮转圈、禁用） */
    sending: Boolean = false,
    /** 我赞过的评论 id：心是实心还是空心 */
    liked: Set<String> = emptySet(),
    /** 正在回复谁（空 = 在视频下发新评论） */
    replyToName: String = "",
    onLike: (VideoComment) -> Unit = {},
    /** 点「回复」：把输入框切到回复态；再点一次取消 */
    onReply: (VideoComment) -> Unit = {},
    onCancelReply: () -> Unit = {},
    onSubmit: (String) -> Unit = {},
    /** 带图发：文案 + 图一起交上去（不带的源界面不会走到这里） */
    onSubmitWithImages: (String, List<com.yanchi.music.data.model.CommentImage>) -> Unit = { t, _ -> onSubmit(t) },
) {
    val listState = rememberLazyListState()
    // 滚到倒数第 3 条就静默要下一页；不用「加载更多」按钮，抖音那套手感。
    // 触发只认「用户真的滚了」（first/last visible 变了）：以前用 nearEnd 的 Boolean 当 key，
    // 追加一页后 size 变 → effect 重跑 → 还在底部 → 立刻再要一页，实测 3 分钟自动拉了 1300 条，
    // 这种连环请求也正好容易被 B 站当爬虫（-352）。
    // 发评成功会把新评论插进列表头部，列表整体下移 —— 用户正看着某一条时会觉得"列表自己刷新了"。
    // 这里只在「头部多了 N 条」时把滚动位置补回去，保持视口不动。
    var prevSize by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(comments.size) }
    var prevHead by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(comments.firstOrNull()?.id) }
    androidx.compose.runtime.LaunchedEffect(comments.size, comments.firstOrNull()?.id) {
        val head = comments.firstOrNull()?.id
        val grew = comments.size - prevSize
        if (grew > 0 && head != prevHead && listState.firstVisibleItemIndex > 0) {
            runCatching { listState.scrollToItem(listState.firstVisibleItemIndex + grew) }
            com.yanchi.music.core.log.YLog.i("comments", "头部插入 $grew 条，视口下移 $grew 保持不动")
        }
        prevSize = comments.size
        prevHead = head
    }
    val curComments by rememberUpdatedState(comments)
    val curMore by rememberUpdatedState(moreLoading)
    val curHasMore by rememberUpdatedState(hasMore)
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            (listState.firstVisibleItemIndex to (info.visibleItemsInfo.lastOrNull()?.index ?: -1))
        }.collect { (first, last) ->
            com.yanchi.music.core.log.YLog.i(
                "comments", "scroll first=$first last=$last size=${curComments.size} hasMore=$curHasMore"
            )
            if (curHasMore && !curMore && last >= 0 && last >= curComments.size - 3) onLoadMore()
        }
    }
    // 面板占满 84%，列表用 weight 撑开：以前 LazyColumn 写死 heightIn(max=420.dp)，
    // 在竖屏上只占半屏，用户想「一甩滑到底」时手指往往从列表外面起手，于是被判成点空白关掉（B1）。
    SheetScaffold(
        title = if (count > 0) "评论 $count" else "评论",
        onClose = onClose,
        side = side,
        fullHeight = true,
    ) {
        if (loading) {
            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Palette.Amber, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    // 抖音这类源要开页面现算签名，实测 5–15 秒。只给一个圈，用户会以为卡死了，
                    // 一遍遍关掉再打开——每次关开都是一次新的现签，反而更慢。
                    if (waitHint != null) {
                        Text(
                            waitHint,
                            color = Color(0xFF9AA0A6),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
            }
        } else if (comments.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Forum, null, tint = Color(0xFF6F7278), modifier = Modifier.size(26.dp))
                Spacer(Modifier.height(10.dp))
                Text(error ?: "还没有评论", color = Color(0xFF9AA0A6), fontSize = 13.sp)
                if (error != null && onRetry != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "点这里重试",
                        color = Palette.Amber,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onRetry() }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        } else {
            // 翻页/重试时同一个 rpid / cid 可能进两次，LazyColumn 的 key 一撞就直接抛
            // `Key "…" was already used` 把整个 App 干掉（评论区最容易踩）。渲染前按 id 去重。
            val rows = comments.distinctBy { it.id }
            LazyColumn(
                // fill=false：列表按内容高度长，长到面板上限（84%）才开始滚动。
                // 原来是 fill=true，列表只有几条也把面板拉到 84%，底下全是空。
                Modifier.fillMaxWidth().weight(1f, fill = false),
                state = listState,
            ) {
                items(rows, key = { it.id }) { c ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        val tappable = c.userMid > 0L || c.userSecUid.isNotBlank()
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(Color(0xFF26262B))
                                .clickable(enabled = tappable) { onOpenUser(c) },
                            contentAlignment = Alignment.Center,
                        ) {
                            AsyncImage(
                                model = c.avatar,
                                contentDescription = null,
                                modifier = Modifier.size(32.dp).clip(CircleShape),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                c.user,
                                color = if (tappable) Color(0xFFB9BEC6) else Color(0xFF9AA0A6),
                                fontSize = 11.sp,
                                modifier = Modifier.clickable(enabled = tappable) { onOpenUser(c) },
                            )
                            Spacer(Modifier.height(3.dp))
                            // 表情：有接口真图就画图，没有就留着码（不再用 Unicode 假扮）
                            EmoteText(
                                text = c.text,
                                emotes = remember(c.emotes, emoteRev, c.platform) {
                                    com.yanchi.music.data.source.SourceRegistry.emote(c.platform).merged(c.emotes)
                                },
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp,
                                color = Color(0xFFE8E8EA),
                            )
                            Spacer(Modifier.height(5.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(timeAgo(c.timeSec), color = Color(0xFF6F7278), fontSize = 10.sp)
                                Spacer(Modifier.width(12.dp))
                                // 心：点过就是实心琥珀色。点赞走源的能力接口（点不了时源会回原因），
                                // 界面这里不判断「是哪个平台」
                                val mine = liked.contains(c.id)
                                // 「♥/♡」当按钮太糊（空心那半个字在暗底上几乎看不见），换成图标：
                                // 实心琥珀 = 点过，空心灰 = 没点。点不了时（没登录/源不支持写）也不点亮
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable(enabled = canWrite) { onLike(c) },
                                ) {
                                    Icon(
                                        if (mine) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                        contentDescription = if (mine) "取消点赞" else "点赞",
                                        tint = if (mine) Palette.Amber else Color(0xFF6F7278),
                                        modifier = Modifier.size(11.dp),
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        formatLikes(c.likes),
                                        color = if (mine) Palette.Amber else Color(0xFF6F7278),
                                        fontSize = 10.sp,
                                    )
                                }
                                if (canWrite) {
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        "回复",
                                        color = Color(0xFF6F7278),
                                        fontSize = 10.sp,
                                        modifier = Modifier.clickable { onReply(c) },
                                    )
                                }
                                // 原来只认首屏的 rcount：B 站新版接口大量评论回 rcount=0，
                                // 明明有回复却没有入口（B11-b）。改成「先给入口，点了再探真实条数」：
                                // 有 rcount 就写条数，没有就写「查看回复」，点开空就当场说「没有回复」。
                                run {
                                    val opened = replies[c.rootId] != null
                                    val busy = repliesLoading.contains(c.rootId)
                                    // 没有回复就不给入口：以前 rcount=0 也画「查看回复」，点开空列表更假。
                                    // 只有「接口给了条数」「正在拉」「已经展开」三种情况才出现这一行。
                                    if (busy || opened || c.replyCount > 0) {
                                        Spacer(Modifier.width(14.dp))
                                        Text(
                                            when {
                                                busy -> "加载回复…"
                                                opened -> "收起回复"
                                                else -> "展开 ${c.replyCount} 条回复"
                                            },
                                            color = Palette.Amber,
                                            fontSize = 10.sp,
                                            modifier = Modifier.clickable {
                                                if (busy) Unit
                                                else if (opened) onCollapseReplies(c) else onLoadReplies(c)
                                            },
                                        )
                                    }
                                }
                            }
                            val kids = replies[c.rootId].orEmpty()
                            kids.forEach { r ->
                                Row(
                                    Modifier.fillMaxWidth().padding(top = 8.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    // 层级竖线只占 2dp，不参与对齐：以前回复行没有头像，
                                    // 和主评论并排看分不清谁说的（念澄要「展开回复也显示对应头像」）
                                    Box(
                                        Modifier.width(2.dp).height(20.dp).background(Color(0xFF3A3A40)),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        Modifier.size(20.dp).clip(CircleShape).background(Color(0xFF26262B))
                                            .clickable(enabled = r.userMid > 0L || r.userSecUid.isNotBlank()) { onOpenUser(r) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        AsyncImage(
                                            model = r.avatar,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp).clip(CircleShape),
                                        )
                                    }
                                    Spacer(Modifier.width(7.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row {
                                            Text(
                                                "${r.user}：",
                                                color = Color(0xFFD6D6DA),
                                                fontSize = 12.sp,
                                                lineHeight = 18.sp,
                                                modifier = Modifier.clickable(
                                                    enabled = r.userMid > 0L || r.userSecUid.isNotBlank(),
                                                ) { onOpenUser(r) },
                                            )
                                            EmoteText(
                                                text = r.text,
                                                emotes = remember(r.emotes, emoteRev, r.platform) {
                                                    com.yanchi.music.data.source.SourceRegistry.emote(r.platform).merged(r.emotes)
                                                },
                                                fontSize = 12.sp,
                                                lineHeight = 18.sp,
                                                color = Color(0xFFD6D6DA),
                                            )
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(timeAgo(r.timeSec), color = Color(0xFF6F7278), fontSize = 9.sp)
                                            Spacer(Modifier.width(10.dp))
                                            val kidMine = liked.contains(r.id)
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.clickable(enabled = canWrite) { onLike(r) },
                                            ) {
                                                Icon(
                                                    if (kidMine) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                                    contentDescription = if (kidMine) "取消点赞" else "点赞",
                                                    tint = if (kidMine) Palette.Amber else Color(0xFF6F7278),
                                                    modifier = Modifier.size(10.dp),
                                                )
                                                Spacer(Modifier.width(2.dp))
                                                Text(
                                                    formatLikes(r.likes),
                                                    color = if (kidMine) Palette.Amber else Color(0xFF6F7278),
                                                    fontSize = 9.sp,
                                                )
                                            }
                                            if (canWrite) {
                                                Spacer(Modifier.width(10.dp))
                                                Text(
                                                    "回复",
                                                    color = Color(0xFF6F7278),
                                                    fontSize = 9.sp,
                                                    modifier = Modifier.clickable { onReply(r) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (hasMore || moreLoading) {
                    item {
                        Box(
                            Modifier.fillMaxWidth().height(48.dp)
                                .clickable(enabled = !moreLoading) { onLoadMore() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (moreLoading) {
                                CircularProgressIndicator(color = Palette.Amber, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text("加载更多评论", color = Palette.Amber, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        // 面板里的列表在模拟器上拖不动（拖动会被底下的视频翻页吃掉），
        // 所以除了滚到底自动加载，这里再给一个明确可点的翻页入口。
        if (hasMore || moreLoading) {
            Box(
                Modifier.fillMaxWidth().height(44.dp).clickable(enabled = !moreLoading) { onLoadMore() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (moreLoading) "加载中…" else "加载更多评论",
                    color = Palette.Amber,
                    fontSize = 12.sp,
                )
            }
        }
        // 发评论框：一直留在面板底部（面板是竖屏抽屉，不能让它跟着列表滚走）
        CommentComposer(
            canWrite = canWrite,
            canPostImages = canPostImages,
            sending = sending,
            replyToName = replyToName,
            platform = platform,
            emoteRev = emoteRev,
            ownerKey = ownerKey,
            onCancelReply = onCancelReply,
            onSubmit = onSubmitWithImages,
        )
    }
}

/**
 * 一条评论最多带几张图。
 *
 * 9 不是我们定的：B 站 web 端评论配图上限就是 9 张，超过的被站方拒。
 * 界面按同一个数收，用户选到第 10 张时按钮直接置灰（而不是选完再被服务端退回）。
 */
private const val MAX_COMMENT_IMAGES = 9

/** 界面里的一张贴图：`uri` 给缩略图用，`image` 是交给源的字节与尺寸 */
private class PickedImage(val uri: Uri, val image: com.yanchi.music.data.model.CommentImage)

/**
 * 把相册里选中的一张图读成 [CommentImage]。
 *
 * 长边压到 1080、JPEG 86：B 站图床收原图，但一条评论四张原图会有十几 MB，
 * 在手机流量上是灾难。原图本来就小（没缩放、重压反而更大）时直接用原字节，不做二次压缩。
 */
private fun readCommentImage(
    ctx: android.content.Context,
    uri: Uri,
): com.yanchi.music.data.model.CommentImage? = runCatching {
    val raw = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
    val ow = bounds.outWidth
    val oh = bounds.outHeight
    if (ow <= 0 || oh <= 0) return null
    val scale = minOf(1f, 1080f / maxOf(ow, oh).toFloat())
    val src = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
    val scaled = if (scale >= 1f) src else Bitmap.createScaledBitmap(
        src,
        (ow * scale).toInt().coerceAtLeast(1),
        (oh * scale).toInt().coerceAtLeast(1),
        true,
    )
    val out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, 86, out)
    val jpeg = out.toByteArray()
    val keepRaw = scale >= 1f && raw.size <= jpeg.size
    val mime = if (keepRaw) (ctx.contentResolver.getType(uri) ?: "image/jpeg") else "image/jpeg"
    com.yanchi.music.data.model.CommentImage(
        bytes = if (keepRaw) raw else jpeg,
        mime = mime,
        width = scaled.width,
        height = scaled.height,
    )
}.getOrNull()

/**
 * 底部发评论 / 回复框。
 *
 * 为什么单独一个 composable：这个框要在「回复态」和「发新评论态」之间切换，
 * 文字、提示语、按钮都变，塞在面板里会把那边已经 200 行的 Column 撑得更难读。
 *
 * 登录态检查不放在这里：能不能写由 [canWrite] 决定（来自源的 canWriteComments），
 * 真发出去之后没登录、csrf 过期这些由源回 NeedLogin，界面只负责把话说清。
 */
@Composable
private fun CommentComposer(
    canWrite: Boolean,
    canPostImages: Boolean,
    sending: Boolean,
    replyToName: String,
    platform: String,
    emoteRev: Int,
    ownerKey: String,
    onCancelReply: () -> Unit,
    onSubmit: (String, List<com.yanchi.music.data.model.CommentImage>) -> Unit,
) {
    // 用 TextFieldValue 而不是 String：插表情必须知道光标在哪，插完还要把光标放到码后面，
    // 否则连点两个表情要么全插到末尾、要么覆盖前面的内容。
    var value by remember { mutableStateOf(TextFieldValue("")) }
    var picker by remember { mutableStateOf(false) }

    // ---- 待发图片 ----
    // 图在界面这一层选、读、压好，交给源的是「字节 + 尺寸」；`Uri` 不出这一层（data 层不碰 Android）。
    // 缩略图直接用 Uri 画，省一次解码。
    var pics by remember { mutableStateOf<List<PickedImage>>(emptyList()) }
    var reading by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_COMMENT_IMAGES)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            reading = true
            val made = withContext(Dispatchers.IO) {
                // 已选够就不再加：B 站一条评论上限 9 张，系统选择器也只放 9 张进来，
                // 这里再按剩余额度截一次，防止「先选 7 张、再选时又挑了 9 张」叠成 16 张
                val room = MAX_COMMENT_IMAGES - pics.size
                uris.take(room).mapNotNull { u -> readCommentImage(ctx, u)?.let { PickedImage(u, it) } }
            }
            pics = (pics + made).take(MAX_COMMENT_IMAGES)
            reading = false
        }
    }
    // 切到另一条视频：草稿图和草稿文字一起清掉（否则会把上一条的图带到下一条评论里）
    LaunchedEffect(ownerKey) {
        if (ownerKey.isNotBlank()) {
            if (pics.isNotEmpty()) pics = emptyList()
            if (value.text.isNotEmpty()) value = TextFieldValue("")
        }
    }
    val kb = LocalSoftwareKeyboardController.current
    val replying = replyToName.isNotBlank()
    // 面板和键盘互斥：以前只靠 onFocusChanged 收面板，但「面板开着时点输入框」这条路上
    // 焦点本来就在输入框里、不会产生焦点变化事件，于是面板和键盘同时存在，固定高度相加
    // 把抽屉 84% 的高度撑破、塞不下的部分被裁。改成盯 ime 本身。
    val imeUp = imeOnScreen()
    LaunchedEffect(imeUp) { if (imeUp && picker) picker = false }

    // 表情表跟着平台 + 缓存版本走：图从远端切到本地文件后 rev 会变，这里重取一次
    val emoteGroups = remember(platform, emoteRev) {
        com.yanchi.music.data.source.SourceRegistry.emote(platform).groups()
    }
    val emoteUrls = remember(platform, emoteRev) {
        com.yanchi.music.data.source.SourceRegistry.emote(platform).merged(emptyMap())
    }
    // 文案不再按站写死：谁空就说谁，名字问注册表（未注册的站会被说成「未知」，如实）
    val emoteTip = if (emoteGroups.isEmpty()) {
        val who = com.yanchi.music.data.source.SourceRegistry.label(platform)
        "${who}的表情包要在登录后、或等表拉下来才有"
    } else null

    fun insert(code: String) {
        val r = insertEmote(value.text, value.selection.min, value.selection.max, code) ?: return
        value = TextFieldValue(r.first, selection = TextRange(r.second))
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        if (replying) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("回复 @$replyToName", color = Palette.Amber, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                Text("取消", color = Color(0xFF9AA0A6), fontSize = 11.sp, modifier = Modifier.clickable { onCancelReply() })
            }
        }
        // 已选图片：最多 9 张，一行摆不下（9×52dp 超过屏宽），所以用 FlowRow 自动换行，
        // 不用 Row —— Row 不换行，第 6 张起会被裁到屏幕外面去。
        if (pics.isNotEmpty() || reading) {
            FlowRow(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                pics.forEach { p ->
                    Box {
                        AsyncImage(
                            model = p.uri,
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)),
                        )
                        Box(
                            Modifier.size(16.dp).clip(CircleShape)
                                .background(Color(0xCC000000))
                                .align(Alignment.TopEnd)
                                .clickable(enabled = !sending) {
                                    pics = pics.filter { it !== p }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Close, "移除", tint = Color.White, modifier = Modifier.size(11.dp))
                        }
                    }
                }
                if (reading) {
                    // 读图占位：和缩略图同尺寸，别让这一行在读图时塌成 0 高又弹回来
                    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            color = Palette.Amber,
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = { if (it.text.length <= 500) value = it },
                enabled = canWrite && !sending,
                singleLine = false,
                maxLines = 3,
                modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                    .background(Color(0xFF1E1E23), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .onFocusChanged { if (it.isFocused) picker = false },
                textStyle = TextStyle(color = Color(0xFFE8E8EA), fontSize = 13.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Palette.Amber),
                decorationBox = { inner ->
                    if (value.text.isEmpty()) {
                        Text(
                            when {
                                !canWrite -> "这个源还不支持发评论"
                                replying -> "回复 @$replyToName…"
                                else -> "说点什么…"
                            },
                            color = Color(0xFF6F7278),
                            fontSize = 13.sp,
                        )
                    }
                    inner()
                },
            )
            if (canWrite) {
                // 选图（只有声明了 canPostImages 的源才有）：走系统相册，多选
                if (canPostImages) {
                    Spacer(Modifier.width(4.dp))
                    Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !sending && !reading &&
                                pics.size < MAX_COMMENT_IMAGES) {
                                picker = false
                                kb?.hide()
                                photoPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Image,
                            "图片",
                            tint = if (pics.size < MAX_COMMENT_IMAGES) Color(0xFF9AA0A6) else Color(0xFF4A4A52),
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (picker) Color(0xFF33333B) else Color.Transparent)
                        .clickable(enabled = !sending) {
                            picker = !picker
                            // 面板和键盘不叠着占屏：开面板就收键盘，点输入框再抬起来
                            if (picker) kb?.hide()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.SentimentSatisfied,
                        "表情",
                        tint = if (picker) Palette.Amber else Color(0xFF9AA0A6),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            // 只有图没文字也能发（B 站允许纯图评论）
            val canSend = canWrite && !sending && !reading && (value.text.isNotBlank() || pics.isNotEmpty())
            Box(
                Modifier.height(38.dp).widthIn(min = 60.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (canSend) Palette.Amber else Color(0xFF2A2A30))
                    .clickable(enabled = canSend) {
                        onSubmit(value.text, pics.map { it.image })
                        value = TextFieldValue("")
                        pics = emptyList()
                        picker = false
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (sending) {
                    CircularProgressIndicator(color = Color(0xFF101014), modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Text(
                        "发送",
                        color = if (canSend) Color(0xFF101014) else Color(0xFF6F7278),
                        fontSize = 13.sp,
                    )
                }
            }
        }
        // 表情面板：与 [EmotePicker] 同高的区域，弹在输入行下方，不挤压上面的评论列表
        if (picker) {
            Spacer(Modifier.height(6.dp))
            EmotePicker(
                groups = emoteGroups,
                urls = emoteUrls,
                onPick = { insert(it) },
                tip = emoteTip,
            )
        }
    }
}

private fun timeAgo(sec: Long): String {
    if (sec <= 0L) return ""
    val diff = System.currentTimeMillis() / 1000 - sec
    return when {
        diff < 3600 -> "${diff / 60} 分钟前"
        diff < 86400 -> "${diff / 3600} 小时前"
        diff < 86400 * 30 -> "${diff / 86400} 天前"
        else -> "${diff / (86400 * 30)} 个月前"
    }
}

private fun formatLikes(n: Int): String = when {
    n >= 10_000 -> String.format("%.1f万", n / 10_000f)
    n >= 1_000 -> String.format("%.1fk", n / 1_000f)
    else -> n.toString()
}
