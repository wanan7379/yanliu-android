package com.yanchi.music.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.ui.components.ThinSeekBar
import com.yanchi.music.ui.format.formatPlayTime
import com.yanchi.music.ui.screens.mv.BusDebugPanel
import com.yanchi.music.ui.screens.mv.BusPanelAutoOpen
import com.yanchi.music.ui.screens.mv.CommentsPanel
import com.yanchi.music.ui.screens.mv.MvSocialActions
import com.yanchi.music.ui.screens.mv.MvSocialUi
import com.yanchi.music.ui.screens.mv.VideoSettingsPanel
import com.yanchi.music.ui.theme.Palette

/**
 * 视频流页盖在画面上的那一层：底部一栏（播放 / 时间 / 弹幕 / 设置 / 全屏）、
 * 右侧竖排（评论 / 分享）、三张抽屉、拖动时间胶囊、2x 提示、底部细进度条。
 *
 * 0.28.0 按 B 站播放页的摆法重排（真机截图对齐）：底部是一条紧凑横栏（B 站是
 * 「暂停 · 弹 · 发弹幕 · 字幕 · 倍速 · 自动」那一排），互动入口竖排在右侧
 * （B 站是「赞 / 评论 / 踩 / 收藏 / 分享」那一列）。**做不到的不画**：
 * 点赞、踩、收藏、投币都要登录态接口，视频侧没有这几个动作（直播的关注不能拿来用），
 * 「发弹幕」输入条同理 —— 视频弹幕只有读没有写，所以这里没有输入框，不摆假入口。
 */
@Composable
internal fun BoxScope.VideoFeedOverlays(
    /** 当前这一条：分享要它（列表里可能已经翻走，所以由外面传当前页那一条） */
    item: MvItem?,
    playing: Boolean,
    social: MvSocialUi,
    socialActions: MvSocialActions,
    bottomPad: Dp,
    posMs: Long,
    durMs: Long,
    scrubMs: Long?,
    speedHint: Boolean,
    onSeek: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    /** 进全屏播放页（B 站竖屏底部那个「详情页 / 全屏」） */
    onOpenPlayer: () -> Unit,
) {
    val ctx = LocalContext.current
    var feedSettings by remember { mutableStateOf(false) }
    var busOpen by remember { mutableStateOf(BusPanelAutoOpen.take()) }

    if (feedSettings) {
        VideoSettingsPanel(
            danmakuOn = social.danmakuOn,
            danmakuOpacity = social.danmakuOpacity,
            danmakuArea = social.danmakuArea,
            danmakuSize = social.danmakuSize,
            danmakuSpeed = social.danmakuSpeed,
            onToggleDanmaku = { socialActions.onToggleDanmaku() },
            onOpacity = { socialActions.onDanmakuOpacity(it) },
            onArea = { socialActions.onDanmakuArea(it) },
            onSize = { socialActions.onDanmakuSize(it) },
            onSpeed = { socialActions.onDanmakuSpeed(it) },
            onClose = { feedSettings = false },
            timerMin = social.timerMin,
            autoNext = social.autoNext,
            repeat = social.repeat,
            pauseAtEnd = social.pauseAtEnd,
            bgAudio = social.bgAudio,
            autoRotate = social.autoRotate,
            onTimer = { socialActions.onTimer(it) },
            onEndAction = { a, b, c -> socialActions.onEndAction(a, b, c) },
            onBgAudio = { socialActions.onBgAudio() },
            onAutoRotate = { socialActions.onAutoRotate(it) },
            onOpenBus = { feedSettings = false; busOpen = true },
            side = false,
        )
    }

    if (busOpen) {
        BusDebugPanel(
            onClose = { busOpen = false },
            side = false,
            bottomSpace = 92.dp,
        )
    }

    // 右侧竖排：评论（有真实条数就写数字）+ 分享（能拼出站内链接才摆）。
    // B 站这一列还有赞 / 踩 / 收藏，那三个都是要登录态的写操作，视频侧没有对应能力，不摆。
    Column(
        Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 10.dp, bottom = bottomPad + 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RailButton(
            icon = { tint ->
                Icon(Icons.Rounded.Forum, contentDescription = "评论", tint = tint, modifier = Modifier.size(22.dp))
            },
            label = if (social.commentCount > 0) shortCount(social.commentCount) else "",
            onClick = { socialActions.onOpenComments() },
        )
        val shareUrl = item?.let { shareUrlOf(it) }.orEmpty()
        if (shareUrl.isNotBlank()) {
            Spacer(Modifier.height(14.dp))
            RailButton(
                icon = { tint ->
                    Icon(Icons.Rounded.Share, contentDescription = "分享", tint = tint, modifier = Modifier.size(22.dp))
                },
                label = "",
                onClick = {
                    // 分享只发一条文字链接：站内卡片要各家的分享签名，做不了就不假装
                    val text = buildString {
                        append(item?.title.orEmpty())
                        if (isNotEmpty()) append('\n')
                        append(shareUrl)
                    }
                    runCatching {
                        ctx.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, text)
                                    putExtra(Intent.EXTRA_SUBJECT, item?.title.orEmpty())
                                },
                                "分享视频",
                            )
                        )
                    }
                },
            )
        }
    }

    // 底部一栏（B 站摆法：播放键在最左，弹幕开关跟着，时间在它右边；设置与全屏贴最右）
    Row(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, bottom = bottomPad + 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(onClick = onTogglePlay),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (playing) "暂停" else "播放",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.width(2.dp))
        DanmakuBox(on = social.danmakuOn, onClick = { socialActions.onToggleDanmaku() })
        if (durMs > 0L) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = formatPlayTime(posMs) + " / " + formatPlayTime(durMs),
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.9f),
            )
        }
        Spacer(Modifier.weight(1f))
        // 播放设置原来是一颗浮在右下的齿轮（会压到互动竖排），收进这一栏
        Icon(
            Icons.Rounded.Settings,
            contentDescription = "播放设置",
            tint = Color.White.copy(alpha = 0.9f),
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable { feedSettings = true }
                .padding(6.dp),
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            Icons.Filled.Fullscreen,
            contentDescription = "全屏播放",
            tint = Color.White,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onOpenPlayer)
                .padding(6.dp),
        )
    }

    // 横向拖动时把落点和总时长摆在画面中间，和底部进度条同一个时间轴
    scrubMs?.let { target ->
        Text(
            text = formatPlayTime(target) + "  /  " + formatPlayTime(durMs),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            modifier = Modifier
                .align(Alignment.Center)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xCC000000))
                .padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }

    // 长按 2 倍速期间一直挂着，不跟其它控件一起收
    if (speedHint) {
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 56.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0xCC000000))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("2x", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.Amber)
            Spacer(Modifier.width(6.dp))
            Text("倍速播放中 · 松手回 1x", fontSize = 11.sp, color = Color.White)
        }
    }

    // 底部一条细进度条，抖音那样贴底，不铺黑底也不带按钮行
    ThinSeekBar(
        // 横向拖动时进度条跟着手指动，指纹位置和数字一起变
        positionMs = scrubMs ?: posMs,
        durationMs = durMs,
        onSeek = onSeek,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth(),
    )

    if (social.commentsOpen) {
        CommentsPanel(
            comments = social.comments,
            loading = social.commentsLoading,
            error = social.commentsError,
            count = social.commentCount,
            platform = social.platform,
            onClose = { socialActions.onCloseComments() },
            onRetry = if (social.commentsError != null) ({ socialActions.onRetryComments() }) else null,
            moreLoading = social.commentsMore,
            hasMore = social.commentsHasMore,
            replies = social.replies,
            repliesLoading = social.repliesLoading,
            emoteRev = social.emoteRev,
            onLoadMore = { socialActions.onLoadMoreComments() },
            onLoadReplies = { socialActions.onLoadReplies(it) },
            onCollapseReplies = { socialActions.onCollapseReplies(it) },
            onOpenUser = { socialActions.onOpenUser(it) },
            canWrite = social.canWriteComments,
            canPostImages = social.canPostImages,
            // 这批评论属于哪条视频：切条时输入框里的草稿图跟着清掉
            ownerKey = social.commentsFor,
            waitHint = if (social.commentsNeedPage) "正在取评论签名（能复用的秒出，首次要开页面，约十几秒）" else null,
            sending = social.commentSending,
            liked = social.commentLiked,
            replyToName = social.replyToName,
            onLike = { socialActions.onLikeComment(it) },
            onReply = { socialActions.onReplyComment(it) },
            onCancelReply = { socialActions.onCancelReply() },
            onSubmitWithImages = { t, imgs -> socialActions.onSubmitComment(t, imgs) },
        )
    }
}

/** 右侧竖排的一颗：图标 + 可选数字（B 站竖列就是这个形状，数字在图标下） */
@Composable
private fun RailButton(
    icon: @Composable (Color) -> Unit,
    label: String,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0x59000000))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            icon(Color.White)
        }
        if (label.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(label, fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.Medium)
        }
    }
}

/**
 * 弹幕开关（B 站那个「弹」字方框）：打开时琥珀底，关掉时只留描边。
 * 不画成斜线划掉 —— 这个 App 里所有「关」都是把颜色降下来，保持一致。
 */
@Composable
internal fun DanmakuBox(on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (on) Palette.Amber else Color(0x33000000))
            .border(
                1.dp,
                if (on) Palette.Amber else Color.White.copy(alpha = 0.7f),
                RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "弹",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = if (on) Color.Black else Color.White,
        )
    }
}

/** 竖排里的数字：一万以上折成「1.2万」，跟站内卡片同一套口径 */
private fun shortCount(n: Int): String = when {
    n >= 10_000 -> String.format(java.util.Locale.CHINA, "%.1f万", n / 10_000f).replace(".0万", "万")
    else -> n.toString()
}

/**
 * 站内链接：B 站是 `video/<BV 号>`，抖音是 `video/<aweme_id>`。
 * 拼不出来的（别的源）回空串 —— 调用方据此不摆分享按钮。
 */
internal fun shareUrlOf(item: MvItem): String = when (item.sourceId) {
    "bilibili" -> "https://www.bilibili.com/video/${item.id}"
    // 抖音注册 id 是 "soda"（见 DouyinSource.ID），不是 "douyin"
    "soda" -> "https://www.douyin.com/video/${item.id}"
    else -> ""
}
