package com.yanchi.music.ui

import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.components.AppTab

/**
 * AppScaffold 要用的全部回调，一个数据类装起来。
 *
 * 以前这些是 90 多个平铺的 lambda 参数，签名长到要滚三屏，改一个页面的回调得在
 * 一百多行里找位置；现在按「动作」收成一个对象，往下传也只需要传一个引用。
 * 每一个的语义和默认值都与原来逐条一致（没接的地方 = 什么都不做）。
 */
data class AppActions(
    val onQueryChange: (String) -> Unit,
    val onSearch: () -> Unit,
    val onPlay: (Song) -> Unit,
    val onPlayInQueue: (Int) -> Unit,
    val onCycleRepeatMode: () -> Unit,
    val onSelectQuality: (com.yanchi.music.data.model.Quality) -> Unit,
    val onToggle: () -> Unit,
    val onSeek: (Float) -> Unit,
    val onExpand: () -> Unit,
    val onCollapse: () -> Unit,
    val onNext: () -> Unit,
    val onPrev: () -> Unit,
    val onPlayNext: (Song) -> Unit,
    val onToggleFavorite: (Song) -> Boolean,
    val onRotate: () -> Unit,
    val onRefreshLocal: () -> Unit,
    val onPlayLocalAt: (Int) -> Unit,
    val onRequestLocalPermission: () -> Unit,
    val onLoadMore: () -> Unit = {},
    val onSelectMode: (com.yanchi.music.ui.SearchMode) -> Unit = {},
    val onLoadVideo: () -> Unit = {},
    val onPlayMode: (String) -> Unit = {},
    val onVideoStartPos: (String) -> Long = { 0L },
    val onSaveVideoPos: (String, Long) -> Unit = { _, _ -> },
    val onSaveVideoPage: (Int) -> Unit = {},
    val onLoadMoreVideo: () -> Unit = {},
    val onLoadMoreSearchMv: () -> Unit = {},
    /** 视频流按关键词拉 */
    /** 设置页保存视频流关键词 */
    val onOpenMv: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 切分 P：同一条视频换另一段（cid 变了就要重新取流，位置从 0 开始） */
    val onOpenMvPage: (com.yanchi.music.data.model.MvItem, Long, Int) -> Unit = { _, _, _ -> },
    /** 带播放位置打开 MV（视频流点全屏时用，0 就是从头放） */
    val onOpenMvAt: (com.yanchi.music.data.model.MvItem, Long) -> Unit = { _, _ -> },
    /** 关掉 MV 视频页 */
    val onCloseMv: () -> Unit = {},
    val onPickQuality: (com.yanchi.music.data.model.MvVariant) -> Unit = {},
    val onNeedVideoStream: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    val onNeedVideoSocial: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    val onRetryVideoStream: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    val onVideoStreamBroken: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 视频流起不来时换节点 */
    val onFailoverVideoStream: (com.yanchi.music.data.model.MvItem) -> Boolean = { false },
    /** 播放页起不来时换节点 */
    val onFailoverMvPlayback: () -> Boolean = { false },
    /** 播放页手动挑节点 */
    val onPickMvNode: (String) -> Unit = {},
    val onQualityFailed: () -> Unit = {},
    // 视频社交：弹幕 / 评论 / 播放设置
    val onOpenComments: () -> Unit = {},
    val onCloseComments: () -> Unit = {},
    val onLoadMoreComments: () -> Unit = {},
    /** 评论读失败后重试 */
    val onRetryComments: () -> Unit = {},
    val onLoadReplies: (com.yanchi.music.data.model.VideoComment) -> Unit = {},
    val onCollapseReplies: (com.yanchi.music.data.model.VideoComment) -> Unit = {},
    val onToggleDanmaku: () -> Unit = {},
    val onDanmakuOpacity: (Float) -> Unit = {},
    val onDanmakuArea: (Float) -> Unit = {},
    val onDanmakuSize: (Int) -> Unit = {},
    val onDanmakuSpeed: (Int) -> Unit = {},
    val onVideoTimer: (Int) -> Unit = {},
    val onEndAction: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> },
    val onToggleBgAudio: () -> Unit = {},
    val onAutoRotate: (Boolean) -> Unit = {},
    val onAutoNextMv: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 播放页「重试」：重新解析这条的直链（抖音会重新现签） */
    val onRetryMv: (com.yanchi.music.data.model.MvItem) -> Unit = {},
    /** 打开搜索页前把上一轮的查询/结果/模式清掉 */
    val onResetSearch: () -> Unit = {},
    val onPlayFrom: (List<Song>, Song, String?, String?) -> Unit = { _, _, _, _ -> },
    val onPlayAll: (List<Song>, String?, String?) -> Unit = { _, _, _ -> },
    val onShuffleAll: (List<Song>, String?, String?) -> Unit = { _, _, _ -> },
    val onOpenAlbum: (String, String) -> Unit = { _, _ -> },
    /** 蜻蜓直播电台：没有专辑可进，直接开播 */
    val onPlayLiveRadio: (String, String, String, String?) -> Unit = { _, _, _, _ -> },
    val onMarkQueueKind: (String) -> Unit = {},
    val onCloseAlbum: () -> Unit = {},
    val onOpenArtist: (String, String) -> Unit = { _, _ -> },
    val onCloseArtist: () -> Unit = {},
    val onToggleTheme: (Boolean) -> Unit = {},
    /** 进音乐页时铺热歌榜并开播 */
    val onEnsureHotQueue: () -> Unit = {},
    val onLoadHot: () -> Unit = {},
    /** 发现页导航条切换 / 下拉刷新该栏 / 触底续页 */
    val onDiscoverTab: (DiscoverTab) -> Unit = {},
    val onDiscoverRefresh: () -> Unit = {},
    val onDiscoverMore: () -> Unit = {},
    val onDiscoverMvCat: (String) -> Unit = {},
    val onDiscoverBookCat: (String) -> Unit = {},
    val onDiscoverRadioRegion: (String) -> Unit = {},
    /** 评论写操作：点赞 / 设回复目标 / 取消回复 / 发出去 */
    val onLikeComment: (com.yanchi.music.data.model.VideoComment) -> Unit = {},
    val onReplyComment: (com.yanchi.music.data.model.VideoComment) -> Unit = {},
    val onCancelReply: () -> Unit = {},
    val onSubmitComment: (String, List<com.yanchi.music.data.model.CommentImage>) -> Unit = { _, _ -> },
    /** 直播页：首屏 / 换一批 / 触底续页 / 搜直播间 / 清空搜索 */
    val onLoadLive: (Boolean) -> Unit = {},
    val onLoadMoreLive: () -> Unit = {},
    val onSearchLive: (String) -> Unit = {},
    val onClearLiveSearch: () -> Unit = {},
    val onLoadLiveAreas: () -> Unit = {},
    val onSelectLiveParent: (String) -> Unit = {},
    val onSelectLiveArea: (String) -> Unit = {},
    val onSelectLiveSort: (String) -> Unit = {},
    val onSelectLiveFollow: () -> Unit = {},
    val onToggleLiveFollow: (com.yanchi.music.data.model.LiveRoom) -> Unit = {},
    val onSwitchLivePrimary: (String) -> Unit = {},
    val onEnsureLivePrimary: (String) -> Unit = {},
    val onOpenMvByBvid: (String, Long) -> Unit = { _, _ -> },
)

/**
 * 启动落点与调试直达参数（`am start --es yanting_tab video` 这一类）。
 *
 * 和 [AppActions] 分开：这些是「进来时是什么样」，运行期不会再变；动作是会变的回调。
 */
data class AppLaunch(
    /** 启动落在哪一栏：默认音乐。调试可用 am start --es yanting_tab video 直接落到视频流 */
    val tab: AppTab = AppTab.Music,
    /** 启动就打开搜索页（配合 `--es yanting_search` 取证） */
    val searchOpen: Boolean = false,
    /** 启动就把某源的登录页推上来（`--es yanting_login migu`） */
    val login: String? = null,
    /** 启动就把某个 UP 主主页推上来（`--es yanting_space <mid>`） */
    val space: Long? = null,
    /** 启动就把某个抖音作者主页推上来（`--es yanting_dyspace <sec_uid>`） */
    val douyinSpace: String? = null,
    /** 启动直接播某条 B 站视频（`--es yanting_mv BV1xx…`），给弹幕/图片弹幕取证用 */
    val mvBvid: String? = null,
    /** 配合 [mvBvid] 的起播位置（`--es yanting_mv_start 270000`），默认 24s */
    val mvStartMs: Long = 24_000L,
)
