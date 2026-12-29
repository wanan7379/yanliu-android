package com.yanchi.music.ui

import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.local.PlaybackPrefs
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Shelf
import com.yanchi.music.data.model.ArtistDetail
import com.yanchi.music.data.model.ArtistHit
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.LiveSort
import com.yanchi.music.data.source.MediaKind

/**
 * 状态的域分片。
 *
 * B6 第二刀：`UiState` 是一个 90 多字段的扁平快照，谁都能往里写一格，
 * 于是「播放域每 500ms 写位置」和「搜索域写结果」实际上是同一份对象互相 copy，
 * 一旦两处 copy 基于同一份旧快照，后写的一方会把先写的丢掉。
 *
 * 这里把字段按「谁写、谁读」切成五片，每片一个不可变 data class：
 *  - [PlayerUi]   播放 / 队列 / 歌词 / 音质 / 本地库 / 热歌
 *  - [SearchUi]   搜索 / 分页 / 综合页分区 / 专辑与音乐人详情
 *  - [VideoUi]    MV / 视频流 / 弹幕 / 评论 / 视频播放设置
 *  - [DiscoverUi] 发现页四个分类与它们的分页
 *  - [ShellUi]    跨域的两条：解析中的歌、给用户看的那句话
 *
 * UiState 保持扁平不动（对外 0 改动），但 ViewModel 内部按片发射：
 * 三个 Controller 谁写哪一片，谁就只让那一片的订阅者醒。
 */
data class PlayerUi(
    val current: Song? = null,
    val currentQuality: Quality? = null,
    val quality: Quality = PlaybackPrefs.quality(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playerExpanded: Boolean = false,
    val queue: List<Song> = emptyList(),
    val queueIndex: Int = -1,
    val queueTitle: String? = null,
    val queueCover: String? = null,
    val queueKind: MediaKind = MediaKind.AUDIO,
    val repeatMode: Int = 0,
    val lyrics: List<LyricLine> = emptyList(),
    val lyricsLoading: Boolean = false,
    val favorites: Set<String> = emptySet(),
    val localSongs: List<Song> = emptyList(),
    val localLoading: Boolean = false,
    val localPermission: Boolean = false,
    val hotState: HotState = HotState.Idle,
)

data class SearchUi(
    val query: String = "",
    val results: List<Song> = emptyList(),
    val loading: Boolean = false,
    val page: Int = 0,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val searchMode: SearchMode = SearchMode.SONG,
    val artists: List<ArtistHit> = emptyList(),
    val albums: List<AlbumHit> = emptyList(),
    val albumDetail: AlbumDetail? = null,
    val albumLoading: Boolean = false,
    val mvItems: List<MvItem> = emptyList(),
    val videoItems: List<MvItem> = emptyList(),
    val artistDetail: ArtistDetail? = null,
    val artistLoading: Boolean = false,
)

data class VideoUi(
    val playingMv: MvItem? = null,
    val mvLoading: Boolean = false,
    val mvUrl: String? = null,
    val mvAudioUrl: String? = null,
    val mvQuality: String = "",
    val mvStartMs: Long = 0L,
    val mvPages: List<com.yanchi.music.data.source.VideoPart> = emptyList(),
    val mvPagesFor: String = "",
    val mvPage: Int = 1,
    val mvVariants: List<com.yanchi.music.data.model.MvVariant> = emptyList(),
    val mvNodes: List<String> = emptyList(),
    val videoStreams: Map<String, com.yanchi.music.data.model.MvStream> = emptyMap(),
    val videoStreamErrors: Map<String, Notice> = emptyMap(),
    val mvHeaders: Map<String, String> = emptyMap(),
    val mvCid: Long = 0L,
    val mvDanmaku: List<com.yanchi.music.data.model.DanmakuCue> = emptyList(),
    val mvDanmakuFor: String = "",
    val mvComments: List<com.yanchi.music.data.model.VideoComment> = emptyList(),
    val mvCommentCount: Int = 0,
    val mvCommentsLoading: Boolean = false,
    val mvCommentsFor: String = "",
    val commentsOpen: Boolean = false,
    val commentsError: String? = null,
    val mvCommentsNext: Long = 0L,
    val mvCommentsEnd: Boolean = true,
    val mvCommentsMore: Boolean = false,
    val mvReplies: Map<String, List<com.yanchi.music.data.model.VideoComment>> = emptyMap(),
    val mvRepliesLoading: Set<String> = emptySet(),
    val mvCommentsAid: Long = 0L,
    val commentsCanWrite: Boolean = false,
    val commentsCanPostImages: Boolean = false,
    val commentsNeedPage: Boolean = false,
    val mvCommentsSending: Boolean = false,
    val mvCommentLiked: Set<String> = emptySet(),
    val mvReplyRoot: String = "",
    val mvReplyToName: String = "",
    val mvReplyParent: String = "",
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
)

data class DiscoverUi(
    val discoverTab: DiscoverTab = DiscoverTab.RECOMMEND,
    val discoverLoadedFor: DiscoverTab? = null,
    val discoverVideo: List<MvItem> = emptyList(),
    val discoverVideoPage: Int = 0,
    val discoverMvCat: String = "推荐",
    val discoverMv: List<MvItem> = emptyList(),
    val discoverBookCat: String = "hot",
    val discoverBookModules: List<Shelf> = emptyList(),
    val discoverHosts: List<AlbumHit> = emptyList(),
    val discoverRadios: List<AlbumHit> = emptyList(),
    val discoverRadioRegions: List<Pair<String, String>> = emptyList(),
    val discoverRadioRegion: String = "",
    val discoverLoading: Boolean = false,
    val discoverRefreshing: Boolean = false,
    val discoverHasMore: Boolean = true,
    val discoverMvPage: Int = 0,
    val discoverHostPage: Int = 0,
    val discoverError: String? = null,
)

/** 跨域的两条：谁都会写，单列一片，避免把「一句话提示」挂到某个域里互相踩 */
data class ShellUi(
    val resolvingId: String? = null,
    val notice: Notice? = null,
)

// ==== UiState → 分片（单向投影；UiState 仍是唯一的对外快照）====

internal fun UiState.playerUi() = PlayerUi(
    current = current, currentQuality = currentQuality, quality = quality,
    isPlaying = isPlaying, positionMs = positionMs, durationMs = durationMs,
    playerExpanded = playerExpanded, queue = queue, queueIndex = queueIndex,
    queueTitle = queueTitle, queueCover = queueCover, queueKind = queueKind,
    repeatMode = repeatMode, lyrics = lyrics, lyricsLoading = lyricsLoading,
    favorites = favorites, localSongs = localSongs, localLoading = localLoading,
    localPermission = localPermission, hotState = hotState,
)

internal fun UiState.searchUi() = SearchUi(
    query = query, results = results, loading = loading, page = page,
    loadingMore = loadingMore, hasMore = hasMore, searchMode = searchMode,
    artists = artists, albums = albums, albumDetail = albumDetail,
    albumLoading = albumLoading, mvItems = mvItems, videoItems = videoItems,
    artistDetail = artistDetail, artistLoading = artistLoading,
)

internal fun UiState.videoUi() = VideoUi(
    playingMv = playingMv, mvLoading = mvLoading, mvUrl = mvUrl, mvAudioUrl = mvAudioUrl,
    mvQuality = mvQuality, mvStartMs = mvStartMs, mvPages = mvPages, mvPagesFor = mvPagesFor,
    mvPage = mvPage, mvVariants = mvVariants, mvNodes = mvNodes, videoStreams = videoStreams,
    videoStreamErrors = videoStreamErrors, mvHeaders = mvHeaders, mvCid = mvCid,
    mvDanmaku = mvDanmaku, mvDanmakuFor = mvDanmakuFor, mvComments = mvComments,
    mvCommentCount = mvCommentCount, mvCommentsLoading = mvCommentsLoading,
    mvCommentsFor = mvCommentsFor, commentsOpen = commentsOpen, commentsError = commentsError,
    mvCommentsNext = mvCommentsNext, mvCommentsEnd = mvCommentsEnd, mvCommentsMore = mvCommentsMore,
    mvReplies = mvReplies, mvRepliesLoading = mvRepliesLoading, mvCommentsAid = mvCommentsAid,
    commentsCanWrite = commentsCanWrite, commentsCanPostImages = commentsCanPostImages,
    commentsNeedPage = commentsNeedPage, mvCommentsSending = mvCommentsSending,
    mvCommentLiked = mvCommentLiked, mvReplyRoot = mvReplyRoot, mvReplyToName = mvReplyToName,
    mvReplyParent = mvReplyParent,
    emoteRev = emoteRev,
    danmakuOn = danmakuOn, danmakuOpacity = danmakuOpacity, danmakuArea = danmakuArea,
    danmakuSize = danmakuSize, danmakuSpeed = danmakuSpeed, mvAutoNext = mvAutoNext,
    mvRepeat = mvRepeat, mvPauseAtEnd = mvPauseAtEnd, mvTimerMin = mvTimerMin,
    mvBgAudio = mvBgAudio, mvSmallWindow = mvSmallWindow, mvAutoRotate = mvAutoRotate,
)

internal fun UiState.discoverUi() = DiscoverUi(
    discoverTab = discoverTab, discoverLoadedFor = discoverLoadedFor, discoverVideo = discoverVideo,
    discoverVideoPage = discoverVideoPage, discoverMvCat = discoverMvCat, discoverMv = discoverMv,
    discoverBookCat = discoverBookCat, discoverBookModules = discoverBookModules,
    discoverHosts = discoverHosts, discoverRadios = discoverRadios,
    discoverRadioRegions = discoverRadioRegions, discoverRadioRegion = discoverRadioRegion,
    discoverLoading = discoverLoading, discoverRefreshing = discoverRefreshing,
    discoverHasMore = discoverHasMore, discoverMvPage = discoverMvPage,
    discoverHostPage = discoverHostPage, discoverError = discoverError,
)

/**
 * 直播域。单开一片是因为它写得很勤（换一批、搜一个词），
 * 混进别的片会让整屏重组；而且它跟播放/搜索/视频都无关。
 */
data class LiveUi(
    val rooms: List<com.yanchi.music.data.model.LiveRoom> = emptyList(),
    val answered: List<String> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val page: Int = 0,
    val hasMore: Boolean = true,
    val query: String = "",
    val error: String? = null,
    val areas: List<com.yanchi.music.data.model.LiveArea> = emptyList(),
    val parent: String = "",
    val area: String = "",
    val sort: String = LiveSort.HOT,
    val followed: List<com.yanchi.music.data.model.LiveRoom> = emptyList(),
    val followKeys: Set<String> = emptySet(),
    val followSelected: Boolean = false,
)

internal fun UiState.liveUi() = LiveUi(
    rooms = liveRooms, answered = liveAnswered, loading = liveLoading, refreshing = liveRefreshing,
    page = livePage, hasMore = liveHasMore, query = liveQuery, error = liveError,
    areas = liveAreas, parent = liveParent, area = liveArea, sort = liveSort,
    followed = liveFollowed, followKeys = liveFollowKeys, followSelected = liveFollowSelected,
)

internal fun UiState.shellUi() = ShellUi(resolvingId = resolvingId, notice = notice)
