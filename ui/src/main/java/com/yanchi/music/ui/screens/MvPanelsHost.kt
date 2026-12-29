package com.yanchi.music.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.yanchi.music.ui.screens.mv.BusDebugPanel
import com.yanchi.music.ui.screens.mv.CommentsPanel
import com.yanchi.music.ui.screens.mv.MvSocialActions
import com.yanchi.music.ui.screens.mv.MvSocialUi
import com.yanchi.music.ui.screens.mv.VideoSettingsPanel

/**
 * MV 播放页的三个抽屉：评论、播放设置、总线调试。
 *
 * 这一段原来在 `MvPlayerScreen` 末尾，占了 54 行、几乎全是在传 `social` 的字段。
 * 抽出来后页面只剩三个 `if`，而这里的每个参数都能一眼看出「哪个开关去哪儿」。
 *
 * 用 `MvSocialUi` / `MvSocialActions` 整包传进来而不是拆成 30 个参数：
 * 这两个类本来就是这一页社交状态的唯一来源，拆开只会让调用点更长。
 */
@Composable
internal fun MvPanelsHost(
    social: MvSocialUi,
    socialActions: MvSocialActions,
    isLandscape: Boolean,
    settingsOpen: Boolean,
    busOpen: Boolean,
    onCloseSettings: () -> Unit,
    onCloseBus: () -> Unit,
    onOpenBus: () -> Unit,
) {
    if (social.commentsOpen) {
        CommentsPanel(
            // 横屏时右侧抽屉，左边留画面（0.16.3）
            side = isLandscape,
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
    if (settingsOpen) {
        VideoSettingsPanel(
            side = isLandscape,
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
            onClose = onCloseSettings,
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
            onOpenBus = onOpenBus,
        )
    }
    if (busOpen) {
        BusDebugPanel(
            onClose = onCloseBus,
            side = isLandscape,
        )
    }
}
