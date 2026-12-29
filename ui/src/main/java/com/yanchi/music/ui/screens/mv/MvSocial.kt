package com.yanchi.music.ui.screens.mv

import androidx.compose.runtime.Composable
import com.yanchi.music.data.model.DanmakuCue
import com.yanchi.music.data.model.VideoComment
/**
 * 视频社交状态的一束：弹幕、评论、四个设置。播放页和视频流都按这一份读，
 * 免得每个 Composable 都挂十几个参数（那正是这轮在拆的毛病）。
 */
data class MvSocialUi(
    val danmaku: List<DanmakuCue> = emptyList(),
    /** 这批弹幕/评论属于哪条（`<mvId>:<cid>` / `<mvId>`）；切条时界面拿它判断要不要重拉 */
    val danmakuFor: String = "",
    val commentsFor: String = "",
    val comments: List<VideoComment> = emptyList(),
    val commentsLoading: Boolean = false,
    val commentsError: String? = null,
    val commentCount: Int = 0,
    val commentsOpen: Boolean = false,
    val commentsMore: Boolean = false,
    val commentsHasMore: Boolean = false,
    val replies: Map<String, List<VideoComment>> = emptyMap(),
    val repliesLoading: Set<String> = emptySet(),
    /** 表情包缓存版本（见 EmotePacks）：变了就重算「码 → 图」 */
    val emoteRev: Int = 0,
    val danmakuOn: Boolean = true,
    val danmakuOpacity: Float = 0.9f,
    val danmakuArea: Float = 0.25f,
    val danmakuSize: Int = 1,
    val danmakuSpeed: Int = 1,
    val timerMin: Int = 0,
    val autoNext: Boolean = false,
    val repeat: Boolean = false,
    val pauseAtEnd: Boolean = false,
    val bgAudio: Boolean = true,
    val smallWindow: Boolean = false,
    val autoRotate: Boolean = true,
    /** 来源平台（bilibili / douyin）：弹幕与评论表情按平台各自的码表 */
    val platform: String = "bilibili",
    /** 这个源能不能写评论（发评 / 回复 / 点赞）：由源的 canWriteComments 来，界面不按平台名判断 */
    val canWriteComments: Boolean = false,
    /** 这个源的评论要开页面现签（抖音）：面板 loading 时写一句耗时预期 */
    val commentsNeedPage: Boolean = false,
    /** 这个源发评论能不能带图（B 站能）：界面据此摆不摆图片按钮 */
    val canPostImages: Boolean = false,
    val commentSending: Boolean = false,
    val commentLiked: Set<String> = emptySet(),
    val replyRoot: String = "",
    val replyToName: String = "",
)

/** 对应的回调束；没接的地方给空实现，默认就是「什么也不做」 */
data class MvSocialActions(
    val onOpenComments: () -> Unit = {},
    val onCloseComments: () -> Unit = {},
    val onLoadMoreComments: () -> Unit = {},
    /** 评论读失败后点重试（现签源重来一次） */
    val onRetryComments: () -> Unit = {},
    val onLoadReplies: (VideoComment) -> Unit = {},
    val onCollapseReplies: (VideoComment) -> Unit = {},
    val onOpenUser: (VideoComment) -> Unit = {},
    /** 点赞 / 回复 / 取消回复 / 发评论 */
    val onLikeComment: (VideoComment) -> Unit = {},
    val onReplyComment: (VideoComment) -> Unit = {},
    val onCancelReply: () -> Unit = {},
    val onSubmitComment: (String, List<com.yanchi.music.data.model.CommentImage>) -> Unit =
        { _, _ -> },
    val onToggleDanmaku: () -> Unit = {},
    val onDanmakuOpacity: (Float) -> Unit = {},
    val onDanmakuArea: (Float) -> Unit = {},
    val onDanmakuSize: (Int) -> Unit = {},
    val onDanmakuSpeed: (Int) -> Unit = {},
    val onTimer: (Int) -> Unit = {},
    val onEndAction: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> },
    val onBgAudio: () -> Unit = {},
    val onAutoRotate: (Boolean) -> Unit = {},
    /** 自动连播到下一支；没有下一条就关掉播放页 */
    val onAutoNext: () -> Unit = {},
    val onTimerUp: () -> Unit = {},
)
