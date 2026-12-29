package com.yanchi.music.ui

import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Shelf
import com.yanchi.music.data.model.ArtistDetail
import com.yanchi.music.data.model.ArtistHit
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.discover.Recommend
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.source.LiveSort
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.ui.Notice

/** 发现页顶部导航的三个分类 */
enum class DiscoverTab(val label: String) {
    /** 原来发现页那一屏（今日推荐卡 + 最近播放），挪进导航条的第一个分类 */
    RECOMMEND("推荐"),
    MV("MV"),
    BOOK("听书"),
    RADIO("电台"),
}

/**
 * 音乐页首屏「今日热歌」的状态。
 *
 * 以前是 `hotStatus: Int` 的 0/1/2/3，含义只写在注释里；Compose 里拿魔术数比较，
 * 想加一种状态得回头翻所有分支。换成枚举后漏写分支编译就报。
 */
enum class HotState {
    /** 就绪：热歌已铺好，或还没开始 */
    Idle,
    /** 正在拉 */
    Loading,
    /** 拉失败了（网络/登录态） */
    Failed,
    /** 网易云被关掉了，没有源可铺 */
    SourceOff,
}

/**
 * 搜索范围。原来四个布尔（bookMode / radioMode / mvMode / videoMode）各自独立，
 * 「互斥」靠每次 copy 时手动把另外三个清掉——漏一处就有「听书和电台同时生效」。
 * 枚举只有一个值，互斥是编译期的事。
 */
enum class SearchMode {
    /** 默认：全源混搜歌曲 */
    SONG,
    /** 只听书（有声书源） */
    AUDIOBOOK,
    /** 只电台（电台类源） */
    RADIO,
    /** B 站 MV（关键词自动补 "MV"） */
    MV,
    /** B 站普通视频（同一个搜索线，不补后缀） */
    VIDEO,
    ;

    val isMusic: Boolean get() = this == SONG

    /** 听书 / 电台走音频源，不进 B 站 */
    val isAudioDomain: Boolean get() = this == AUDIOBOOK || this == RADIO

    /** 搜索页顶部那行的标签 */
    val label: String
        get() = when (this) {
            SONG -> "歌曲"
            AUDIOBOOK -> "听书"
            RADIO -> "电台"
            MV -> "MV"
            VIDEO -> "视频"
        }
}

data class UiState(
    val query: String = "",
    val results: List<Song> = emptyList(),
    val loading: Boolean = false,
    /** 懒加载：当前已加载到第几页（0 基），以及是否还有下一页 */
    val page: Int = 0,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val resolvingId: String? = null,
    /** 给用户看的一条话（带分类和可选动作），替代原来裸的 message 字符串 */
    val notice: Notice? = null,
    val current: Song? = null,
    val currentQuality: Quality? = null,
    /** 用户选定的音质档位，取流按它往下降级 */
    val quality: Quality = com.yanchi.music.data.local.PlaybackPrefs.quality(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playerExpanded: Boolean = false,
    val queue: List<Song> = emptyList(),
    val queueIndex: Int = -1,
    /** 队列来自哪张专辑/歌单：播放页和迷你条优先显示它的封面，而不是单曲封面 */
    val queueTitle: String? = null,
    val queueCover: String? = null,
    /** 当前队列的出处类型：song / audiobook / radio / video。历史页按这个分栏 */
    val queueKind: MediaKind = MediaKind.AUDIO,
    /** 0=顺序播放 1=单曲循环 2=随机播放 */
    val repeatMode: Int = 0,
    val lyrics: List<LyricLine> = emptyList(),
    val lyricsLoading: Boolean = false,
    val favorites: Set<String> = emptySet(),
    val localSongs: List<Song> = emptyList(),
    val localLoading: Boolean = false,
    val localPermission: Boolean = false,
    /**
     * 搜索范围。四个布尔（听书 / 电台 / MV / 视频）改成这一个枚举之后，
     * 「互斥」不再靠每次 copy 时手动把另外三个清掉——枚举只有一个值。
     */
    val searchMode: SearchMode = SearchMode.SONG,
    /** 综合页的歌手/专辑分区（网易云 type=100 / type=10；听书模式则是喜马拉雅专辑） */
    val artists: List<ArtistHit> = emptyList(),
    val albums: List<AlbumHit> = emptyList(),
    /** 专辑详情页：非 null 就整屏显示专辑，不再回搜索页重搜 */
    val albumDetail: AlbumDetail? = null,
    /** MV 分类：B 站视频搜索结果（综合页也会带前几条） */
    val mvItems: List<MvItem> = emptyList(),
    /** 搜索页「视频」：和 MV 共用 MvItem，但不补 "MV" 后缀，搜的就是普通视频 */
    val videoItems: List<MvItem> = emptyList(),
    /** 视频/MV 搜索的游标与「还有没有下一页」（搜索结果以前是死列表，翻不动） */
    val videoSearchPage: Int = 0,
    val videoSearchHasMore: Boolean = false,
    val mvSearchPage: Int = 0,
    val mvSearchHasMore: Boolean = false,
    /** 正在放的那支 MV；非空时 AppScaffold 会盖一层视频页 */
    val playingMv: MvItem? = null,
    val mvLoading: Boolean = false,
    /** MV 的 mp4 直链与要带的请求头；视频页自己建 ExoPlayer 来放，不占后台播放器 */
    val mvUrl: String? = null,
    /** dash 分离时的音轨；非空就由播放页合流 */
    val mvAudioUrl: String? = null,
    /** 画质标签（1080P / 720P / 360P），直接显示在视频页副标题 */
    val mvQuality: String = "",
    /** 从别处进来时要接上的播放位置（毫秒）：视频流看了一半点全屏，就从那儿接着放 */
    val mvStartMs: Long = 0L,
    /** B 站这条视频的分 P 列表；空 = 单段（界面上不显示分 P 入口） */
    val mvPages: List<com.yanchi.music.data.source.VideoPart> = emptyList(),
    /** 分 P 列表属于哪条 bvid，切 P 时不用再拉一遍 */
    val mvPagesFor: String = "",
    /** 正在播的是第几 P（从 1 开始） */
    val mvPage: Int = 1,
    /** 这份 dash 里还能选哪些档位；播放页的画质入口列它 */
    val mvVariants: List<com.yanchi.music.data.model.MvVariant> = emptyList(),
    /** 当前这条的可用节点（第一条是正在用的），超过一条时播放页显示「节点」入口 */
    val mvNodes: List<String> = emptyList(),
    /** 视频流每条的直链缓存，VideoScreen 里当前屏自动播放就读它 */
    val videoStreams: Map<String, com.yanchi.music.data.model.MvStream> = emptyMap(),
    /** 哪几条的直链没取到（id -> 短原因），列表里要能「点一下重试」而不是无限转圈 */
    /** 视频取流失败：按视频 id 记一条带分类的提示，UI 才能说清是「风控/没货/需登录」 */
    val videoStreamErrors: Map<String, Notice> = emptyMap(),
    /** 自研播放器的「后台播放」开关：关着就切后台即暂停，开着继续放 */
    val mvHeaders: Map<String, String> = emptyMap(),

    // ==== 视频社交：弹幕 / 评论 / 播放设置（对齐抖音竖屏那套）====
    /** 当前这条 MV 的 cid（B 站才有）；弹幕按它拉 */
    val mvCid: Long = 0L,
    val mvDanmaku: List<com.yanchi.music.data.model.DanmakuCue> = emptyList(),
    /** 弹幕属于哪条视频：切条时用它判断要不要重新拉，避免把上一条的弹幕飘过来 */
    val mvDanmakuFor: String = "",
    val mvComments: List<com.yanchi.music.data.model.VideoComment> = emptyList(),
    val mvCommentCount: Int = 0,
    val mvCommentsLoading: Boolean = false,
    val mvCommentsFor: String = "",
    /** 评论面板开着没有（播放页与视频流共用同一个底部面板） */
    val commentsOpen: Boolean = false,
    /** 评论读不到时的原因（抖音要 a_bogus 现签，这里如实说明，不假装能读） */
    val commentsError: String? = null,
    /** 评论翻页：next 游标 / 还有没有下一页 / 正在加载更多 */
    val mvCommentsNext: Long = 0L,
    val mvCommentsEnd: Boolean = true,
    val mvCommentsMore: Boolean = false,
    /** 已展开的子回复：rootId -> 子评论列表；正在拉的那几条放 loading 集合 */
    val mvReplies: Map<String, List<com.yanchi.music.data.model.VideoComment>> = emptyMap(),
    val mvRepliesLoading: Set<String> = emptySet(),
    val mvCommentsAid: Long = 0L,
    /** 当前源允许写评论吗（发评 / 回复 / 点赞）。由源的 canWriteComments 决定，界面不按平台名判断 */
    val commentsCanWrite: Boolean = false,
    /** 当前源发评论能不能带图（B 站能）：界面据此决定输入框旁有没有图片按钮 */
    val commentsCanPostImages: Boolean = false,
    /** 当前源的评论要开页面现签（抖音）：面板 loading 时据它说明「首次要开页面，约十几秒」 */
    val commentsNeedPage: Boolean = false,
    /** 正在发评论（禁用发送按钮 + 转圈） */
    val mvCommentsSending: Boolean = false,
    /** 我点过赞的评论 id：心是实心还是空心，按它渲染，不再靠本地改 likes 数字猜 */
    val mvCommentLiked: Set<String> = emptySet(),
    /** 回复目标：根评论 id（空 = 在视频下发新评论） */
    val mvReplyRoot: String = "",
    /** 回复目标显示名（「回复 @某某」那行） */
    val mvReplyToName: String = "",
    /** 回复的那条具体评论 id（点子回复的「回复」时用它当 parent；只回楼时等于 mvReplyRoot） */
    val mvReplyParent: String = "",
    /**
     * MV 当前所在平台。**默认空串，不写死某个站**：
     * 空表示「还没从任何内容点进来」，这时由 [com.yanchi.music.data.source.SourceRegistry.primary]
     * 的 `SourceSlot.MV` 主力源槽在运行期决定，界面与状态都不认具体源。
     * 用户从列表点进某条 MV 时，`VideoController` 会用 `mv.sourceId` 把它写成真实来源。
     */
    val mvPlatform: String = "",
    /** 平台表情表 / 本地图缓存的版本号：变一次，评论里所有表情就重算一次映射 */
    val emoteRev: Int = 0,
    val danmakuOn: Boolean = true,
    val danmakuOpacity: Float = 0.9f,
    val danmakuArea: Float = 0.25f,
    val danmakuSize: Int = 1,
    val danmakuSpeed: Int = 1,
    val mvAutoNext: Boolean = false,
    val mvRepeat: Boolean = false,
    val mvPauseAtEnd: Boolean = false,
    val mvTimerMin: Int = 0,
    val mvBgAudio: Boolean = true,
    val mvSmallWindow: Boolean = false,
    val mvAutoRotate: Boolean = true,

    // ==== 发现页三个分类（MV / 听书 / 电台）====
    val discoverTab: DiscoverTab = DiscoverTab.RECOMMEND,
    /** 已经为哪个分类拉过首页数据，用来避免来回切 tab 就重打接口 */
    val discoverLoadedFor: DiscoverTab? = null,

    /** 视频栏（上下滑）：B 站热门流，抖音的进来后按 id/标题去重合并 */
    val discoverVideo: List<MvItem> = emptyList(),
    /** 视频流当前按哪个关键词拉的；空 = 推荐流 */
    val discoverVideoPage: Int = 0,

    /** MV 栏：当前子分类（推荐=音乐区排行榜，其余关键词走站内搜索） */
    val discoverMvCat: String = "推荐",
    val discoverMv: List<MvItem> = emptyList(),

    /** 听书栏：当前子分类（"hot"=热销榜，其余是蜻蜓的真实分类 id） */
    val discoverBookCat: String = "hot",
    /** 听书内容按书架分组：{书架标题 -> 频道列表} */
    val discoverBookModules: List<Shelf> = emptyList(),

    /** 电台栏：主播（横向两行）+ 电台架（按地区/网络台切） */
    val discoverHosts: List<AlbumHit> = emptyList(),
    val discoverRadios: List<AlbumHit> = emptyList(),
    val discoverRadioRegions: List<Pair<String, String>> = emptyList(),
    val discoverRadioRegion: String = "hot",

    val discoverLoading: Boolean = false,
    val discoverRefreshing: Boolean = false,
    val discoverHasMore: Boolean = true,
    val discoverMvPage: Int = 0,
    val discoverHostPage: Int = 0,
    val discoverError: String? = null,
    val albumLoading: Boolean = false,
    /** 音乐人页：非 null 就整屏显示歌手页（对齐汽水的那种头图 + 简介 + 歌曲 + 专辑） */
    val artistDetail: ArtistDetail? = null,
    val artistLoading: Boolean = false,
    /** 音乐页自动热歌：0=就绪/未开始 1=正在拉 2=拉取失败（失败不自动重试，等用户点） */
    val hotState: HotState = HotState.Idle,

    // ==== 直播域 ====

    /** 当前这一屏直播间（推荐流或搜索结果，靠 [liveQuery] 区分） */
    val liveRooms: List<com.yanchi.music.data.model.LiveRoom> = emptyList(),
    /** 本页真给了数据的源（LiveHub.Feed.answered），来源概览按它排 */
    val liveAnswered: List<String> = emptyList(),
    val liveLoading: Boolean = false,
    /** 换一批 / 翻页中（跟首屏 loading 分开，别把整屏刷掉） */
    val liveRefreshing: Boolean = false,
    val livePage: Int = 0,
    val liveHasMore: Boolean = true,
    /** 非空 = 现在显示的是搜索结果 */
    val liveQuery: String = "",
    /** 这一屏为什么是空的：不是「真没有」，是「都挂了」 */
    val liveError: String? = null,
    /** 分区树（一级 + 二级摊平）。空 = 当前源没有分区，界面不画 chip 那排 */
    val liveAreas: List<com.yanchi.music.data.model.LiveArea> = emptyList(),
    /**
     * 分区树取回来的时刻（毫秒），0 = 还没取过。
     *
     * 以前 `loadAreas()` 只看 `liveAreas` 是不是空的，非空就直接 return ——
     * 进程内永不过期，等于「新分区要重启 App 才看得到」。见 `LiveController.loadAreas` 的 6 小时 TTL。
     */
    val liveAreasAt: Long = 0L,
    /**
     * 现在这棵分区树是**按哪个直播源**拉的（源 id）。
     *
     * 分区 id 是站方自己的一套编号，B 站的「网游」和虎牙的「网游」id 对不上 ——
     * 主力源一换还拿旧树去问，得到的就是空列表。所以要把「树来自谁」记下来，
     * 换源后能立刻判定「这棵树作废了」，不用等 6 小时 TTL。空 = 还没拉过。
     */
    val livePrimaryUsed: String = "",
    /** 选中的一级分区 id。空 = 全站推荐/搜索 */
    val liveParent: String = "",
    /** 选中的二级分区 id。空 = 这个一级下的全部 */
    val liveArea: String = "",
    /** 分区房间排序：LiveSort.HOT / LiveSort.LATEST；只影响分区态，不伪造不支持的源 */
    val liveSort: String = LiveSort.HOT,
    /** 「我关注的」本地表（不依赖站点也能显示） */
    val liveFollowed: List<com.yanchi.music.data.model.LiveRoom> = emptyList(),
    /** 已关注的 key（`sourceId:id`），直播间「关注/已关注」按它判断 */
    val liveFollowKeys: Set<String> = emptySet(),
    /** 直播页当前选中的是「关注」分组（不是推荐/分区/搜索） */
    val liveFollowSelected: Boolean = false,
)
