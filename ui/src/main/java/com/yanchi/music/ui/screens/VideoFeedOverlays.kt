package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.components.ThinSeekBar
import com.yanchi.music.ui.screens.mv.BusDebugPanel
import com.yanchi.music.ui.screens.mv.BusPanelAutoOpen
import com.yanchi.music.ui.screens.mv.CommentsPanel
import com.yanchi.music.ui.screens.mv.MvSocialActions
import com.yanchi.music.ui.screens.mv.MvSocialUi
import com.yanchi.music.ui.screens.mv.VideoSettingsPanel
import com.yanchi.music.ui.theme.Palette

/**
 * 视频流页盖在画面上的那一层：设置入口、三张抽屉、评论入口、拖动时间胶囊、2x 提示、底部细进度条。
 *
 * 从 `VideoPagerList` 里搬出来的尾部（原来 146 行，占那个函数的六分之一）。
 * 两个抽屉的开关本来就只在这儿用，所以一起搬进来变成内部状态——页面那边少两个 var。
 *
 * 用 `BoxScope` 扩展是因为每一块都靠 `align` 贴边，这是这一层唯一的定位手段。
 */
@Composable
internal fun BoxScope.VideoFeedOverlays(
    social: MvSocialUi,
    socialActions: MvSocialActions,
    bottomPad: Dp,
    posMs: Long,
    durMs: Long,
    scrubMs: Long?,
    speedHint: Boolean,
    onSeek: (Long) -> Unit,
) {
    var feedSettings by remember { mutableStateOf(false) }
    var busOpen by remember { mutableStateOf(BusPanelAutoOpen.take()) }

    // 播放器设置入口：视频流这一栏也能调设置，不用非得进全屏页（0.16.3）
    Box(
        Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 16.dp, bottom = bottomPad + 118.dp)
            .size(38.dp)
            .clip(CircleShape)
            .background(Color(0x66000000))
            .clickable { feedSettings = true },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            androidx.compose.material.icons.Icons.Rounded.Settings,
            contentDescription = "播放设置",
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
    }

    if (feedSettings) {
        com.yanchi.music.ui.screens.mv.VideoSettingsPanel(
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
        com.yanchi.music.ui.screens.mv.BusDebugPanel(
            onClose = { busOpen = false },
            side = false,
            bottomSpace = 92.dp,
        )
    }

    // 右侧评论入口：站在最下（抖音竖列的最下就是评论），全屏钮让到它上面一格。
    // 有真实条数就写条数，没有就只留图标
    Row(
        Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 16.dp, bottom = bottomPad + 4.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0x66000000))
            .clickable { socialActions.onOpenComments() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Forum,
            contentDescription = "评论",
            tint = Color.White,
            modifier = Modifier.size(16.dp),
        )
        if (social.commentCount > 0) {
            Spacer(Modifier.width(5.dp))
            Text(social.commentCount.toString(), color = Color.White, fontSize = 11.sp)
        }
    }

    // 横向拖动时把落点和总时长摆在画面中间，和底部进度条同一个时间轴
    scrubMs?.let { target ->
        Text(
            text = com.yanchi.music.ui.format.formatPlayTime(target) + "  /  " + com.yanchi.music.ui.format.formatPlayTime(durMs),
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
