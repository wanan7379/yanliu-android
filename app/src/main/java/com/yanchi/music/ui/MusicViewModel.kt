package com.yanchi.music.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.lyrics.LrcParser
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.discover.Recommend
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.LocalLibrary
import com.yanchi.music.data.local.SearchHistory
import com.yanchi.music.data.source.local.LocalSource
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.ArtistDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.ArtistHit
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.model.ResolveFailure
import com.yanchi.music.data.model.ResolveFailReason
import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.auth.LoginSpecs
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.audius.AudiusSource
import com.yanchi.music.data.source.bilibili.BilibiliSource
import com.yanchi.music.data.source.buguyy.BuguyySource
import com.yanchi.music.data.source.fangpi.FangpiSource
import com.yanchi.music.data.source.gequbao.GequbaoSource
import com.yanchi.music.data.source.yinyuedao.YinyuedaoSource
import com.yanchi.music.data.source.kuwo.KuwoSource
import com.yanchi.music.data.source.migu.MiguSource
import com.yanchi.music.data.source.mitu.MituSource
import com.yanchi.music.data.source.netease.NeteaseSource
import com.yanchi.music.player.PlayQueueState
import com.yanchi.music.player.PlayerHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 发现页顶部导航的三个分类 */
enum class DiscoverTab(val label: String) {
    /** 原来发现页那一屏（今日推荐卡 + 最近播放），挪进导航条的第一个分类 */
    RECOMMEND("推荐"),
    MV("MV"),
    BOOK("听书"),
    RADIO("电台"),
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
    val message: String? = null,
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
    val queueKind: String = "song",
    /** 0=顺序播放 1=单曲循环 2=随机播放 */
    val repeatMode: Int = 0,
    val lyrics: List<LyricLine> = emptyList(),
    val lyricsLoading: Boolean = false,
    val favorites: Set<String> = emptySet(),
    val localSongs: List<Song> = emptyList(),
    val localLoading: Boolean = false,
    val localPermission: Boolean = false,
    /** 搜索页选「听书」时只走音频站，不再全源混搜 */
    val bookMode: Boolean = false,
    /** 搜索页选「电台」时只走电台站（荔枝 FM） */
    val radioMode: Boolean = false,
    /** 综合页的歌手/专辑分区（网易云 type=100 / type=10；听书模式则是喜马拉雅专辑） */
    val artists: List<ArtistHit> = emptyList(),
    val albums: List<AlbumHit> = emptyList(),
    /** 专辑详情页：非 null 就整屏显示专辑，不再回搜索页重搜 */
    val albumDetail: AlbumDetail? = null,
    /** MV 分类：B 站视频搜索结果（综合页也会带前几条） */
    val mvItems: List<MvItem> = emptyList(),
    val mvMode: Boolean = false,
    /** 搜索页「视频」：和 MV 共用 MvItem，但不补 "MV" 后缀，搜的就是普通视频 */
    val videoMode: Boolean = false,
    val videoItems: List<MvItem> = emptyList(),
    /** 正在放的那支 MV；非空时 AppScaffold 会盖一层视频页 */
    val playingMv: MvItem? = null,
    val mvLoading: Boolean = false,
    /** MV 的 mp4 直链与要带的请求头；视频页自己建 ExoPlayer 来放，不占后台播放器 */
    val mvUrl: String? = null,
    /** dash 分离时的音轨；非空就由播放页合流 */
    val mvAudioUrl: String? = null,
    /** 画质标签（1080P / 720P / 360P），直接显示在视频页副标题 */
    val mvQuality: String = "",
    /** 这份 dash 里还能选哪些档位；播放页的画质入口列它 */
    val mvVariants: List<com.yanchi.music.data.model.MvVariant> = emptyList(),
    /** 视频流每条的直链缓存，VideoScreen 里当前屏自动播放就读它 */
    val videoStreams: Map<String, com.yanchi.music.data.model.MvStream> = emptyMap(),
    /** 哪几条的直链没取到（id -> 短原因），列表里要能「点一下重试」而不是无限转圈 */
    val videoStreamErrors: Map<String, String> = emptyMap(),
    /** 自研播放器的「后台播放」开关：关着就切后台即暂停，开着继续放 */
    val mvBackgroundPlay: Boolean = false,
    val mvHeaders: Map<String, String> = emptyMap(),

    // ==== 发现页三个分类（MV / 听书 / 电台）====
    val discoverTab: DiscoverTab = DiscoverTab.RECOMMEND,
    /** 已经为哪个分类拉过首页数据，用来避免来回切 tab 就重打接口 */
    val discoverLoadedFor: DiscoverTab? = null,

    /** 视频栏（上下滑）：B 站热门流，抖音的进来后按 id/标题去重合并 */
    val discoverVideo: List<MvItem> = emptyList(),
    val discoverVideoPage: Int = 0,

    /** MV 栏：当前子分类（推荐=音乐区排行榜，其余关键词走站内搜索） */
    val discoverMvCat: String = "推荐",
    val discoverMv: List<MvItem> = emptyList(),

    /** 听书栏：当前子分类（"hot"=热销榜，其余是蜻蜓的真实分类 id） */
    val discoverBookCat: String = "hot",
    /** 听书内容按模块分组：{模块标题 -> 频道列表} */
    val discoverBookModules: List<Pair<String, List<AlbumHit>>> = emptyList(),

    /** 电台栏：主播（荔枝，横向两行）+ 电台列表（蜻蜓，按地区/网络台切） */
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
    val hotStatus: Int = 0,
)

class MusicViewModel(app: Application) : AndroidViewModel(app) {
    /** 顺序即优先级：网易云 > 酷我 > 咪咕 > QQMP3 > buguyy > B站 > Audius */
    private val sources: List<MusicSource> = listOf(
        NeteaseSource(),
        KuwoSource(),
        MiguSource(),
        com.yanchi.music.data.source.qianqian.QianqianSource(),
        com.yanchi.music.data.source.bodian.BodianSource(),
        com.yanchi.music.data.source.fivesing.FiveSingSource(),
        com.yanchi.music.data.source.ximalaya.XimalayaSource(),
        com.yanchi.music.data.source.lizhi.LizhiSource(),
        MituSource(),
        BuguyySource(),
        GequbaoSource(),
        FangpiSource(),
        YinyuedaoSource(),
        BilibiliSource(),
        AudiusSource(),
        com.yanchi.music.data.source.itunes.ITunesSource(),
        com.yanchi.music.data.source.htqyy.HtqyySource(),
        com.yanchi.music.data.source.leedodo.LeedodoSource(),
        com.yanchi.music.data.source.kkws.KkwsSource(),
        com.yanchi.music.data.source.heishan.HeishanSource(),
        com.yanchi.music.data.source.fivesong.FivesongSource(),
        com.yanchi.music.data.source.gequsic.GequkeSource(),
        com.yanchi.music.data.source.gequsic.GequhaiSource(),
        com.yanchi.music.data.source.xiageba.XiagebaSource(),
        // 0.13.0：三个原清单里「卡住」的源，按实测通的路径接回来
        com.yanchi.music.data.source.kugou.KugouSource(),
        com.yanchi.music.data.source.yinyueku.YinyuekuSource(),
        com.yanchi.music.data.source.qq.QQSource(),
        // 0.13.26：两个原来判「不可达 / 要解析器」的站，按实际结构接回来
        com.yanchi.music.data.source.xmfwav.XmfwavSource(),
        com.yanchi.music.data.source.jbsou.JbsouSource(),
        // 0.13.27：蜻蜓 FM（免登录搜索 + 节目直链）
        com.yanchi.music.data.source.qingting.QingtingSource(),
        // 0.13.33：懒人听书（搜索/章节走 HTTP，取流走隐藏 WebView 现签）
        com.yanchi.music.data.source.lrts.LrtsSource(),
    ).also { list ->
        list.forEach { SourceRegistry.register(it) }
        // 本地源只用于解析本地曲目，不参与在线跨源搜索
        SourceRegistry.register(LocalSource())
    }

    private val _state = MutableStateFlow(UiState(favorites = Favorites.all()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** 抖音 feed 里每条视频的 H.264 直链（签名 URL，拿到就能直接播） */
    private val douyinPlays = HashMap<String, String>()

    /** 视频流列表里当前屏的直链缓存（id -> 直链），滑回来不用重解析 */
    private val videoStreamPending = java.util.Collections.synchronizedSet(HashSet<String>())

    /** 失败过的视频 id -> 失败时刻，防止在列表里反复重试同一条 */
    private val videoStreamFailedAt = java.util.Collections.synchronizedMap(HashMap<String, Long>())

    /** 切画质前那一档（quality, videoUrl, audioUrl），新档失败就回退 */
    private var mvLastGood: Triple<String, String, String?>? = null

    private var controller: MediaController? = null
    private var ticker: Job? = null
    private var lyricJob: Job? = null

    /** 从发现页点进某个专辑/电台前，先把它的类型记下来，播放历史按类型分栏 */
    fun markQueueKind(kind: String) {
        if (kind.isBlank()) return
        update { it.copy(queueKind = kind) }
    }

    /** 点专辑进专辑页：不重新走搜索，直接按源拿专辑曲目 */
    fun openAlbum(albumId: String, sourceId: String) {
        update { it.copy(albumLoading = true, albumDetail = null) }
        viewModelScope.launch {
            YLog.i("album", "打开专辑 $albumId ($sourceId)")
            val detail = when (sourceId) {
                "ximalaya" -> (sources.firstOrNull { it.id == "ximalaya" }
                    as? com.yanchi.music.data.source.ximalaya.XimalayaSource)?.albumDetail(albumId)
                "lizhi" -> (sources.firstOrNull { it.id == "lizhi" }
                    as? com.yanchi.music.data.source.lizhi.LizhiSource)?.hostDetail(albumId)
                "qingting" -> (sources.firstOrNull { it.id == "qingting" }
                    as? com.yanchi.music.data.source.qingting.QingtingSource)?.channelDetail(albumId)
                "lrts" -> (sources.firstOrNull { it.id == "lrts" }
                    as? com.yanchi.music.data.source.lrts.LrtsSource)?.bookDetail(albumId)
                else -> (sources.firstOrNull { it.id == sourceId } as? NeteaseSource)?.albumDetail(albumId)
            }
            update {
                it.copy(
                    albumLoading = false,
                    albumDetail = detail,
                    message = if (detail == null) "这张专辑没取到，接口没给数据" else it.message,
                )
            }
            if (detail != null) YLog.i("album", "专辑 ${detail.name}: ${detail.songs.size} 首 / 共 ${detail.totalCount}")
        }
    }

    fun closeAlbum() {
        update { it.copy(albumDetail = null, albumLoading = false) }
    }

    private fun update(block: (UiState) -> UiState) {
        _state.value = block(_state.value)
    }

    fun setQuery(q: String) = update { it.copy(query = q) }

    /**
     * 每次打开搜索页先复位：上一轮的结果、模式、分页都不能留到下一次。
     * 之前是「打开就还是上次那批结果」，容易让人以为搜过了。
     */
    fun resetSearch() {
        update {
            it.copy(
                query = "", results = emptyList(), artists = emptyList(), albums = emptyList(),
                message = null, loading = false, loadingMore = false, page = 0, hasMore = true,
                bookMode = false, radioMode = false, mvMode = false, videoMode = false,
                mvItems = emptyList(), videoItems = emptyList(), resolvingId = null,
            )
        }
    }

    /** 心形按钮：本机收藏，立即反映到列表 */
    fun toggleFavorite(song: Song): Boolean {
        val now = Favorites.toggle(song)
        update { it.copy(favorites = Favorites.all()) }
        YLog.i("favorite", "${if (now) "收藏" else "取消收藏"} ${song.title} (${song.sourceId}/${song.id})")
        return now
    }

    /** 听书 tab：只切搜索范围，不换页面。三个模式互斥，别让「听书」和「电台」同时生效 */
    fun setBookMode(on: Boolean) {
        if (_state.value.bookMode == on) return
        update { it.copy(bookMode = on, radioMode = if (on) false else it.radioMode) }
        if (_state.value.query.isNotBlank()) search()
    }

    /** 电台 tab：只让电台站出手（荔枝 FM），和听书、歌曲都不混 */
    fun setRadioMode(on: Boolean) {
        if (_state.value.radioMode == on) return
        update { it.copy(radioMode = on, bookMode = if (on) false else it.bookMode) }
        if (_state.value.query.isNotBlank()) search()
    }

    /** 搜索页「视频」：同一条 B 站搜索线，只是关键词不补 "MV"，出来的是普通视频 */
    fun setVideoMode(on: Boolean) {
        if (_state.value.videoMode == on) return
        update {
            it.copy(
                videoMode = on,
                mvMode = if (on) false else it.mvMode,
                bookMode = if (on) false else it.bookMode,
                radioMode = if (on) false else it.radioMode,
            )
        }
        if (_state.value.query.isNotBlank()) search()
    }

    /** MV 分类：同样是互斥模式，只让 B 站视频站出来 */
    fun setMvMode(on: Boolean) {
        if (_state.value.mvMode == on) return
        update {
            it.copy(
                mvMode = on,
                videoMode = if (on) false else it.videoMode,
                bookMode = if (on) false else it.bookMode,
                radioMode = if (on) false else it.radioMode,
            )
        }
        if (_state.value.query.isNotBlank()) search()
    }

    /**
     * 点一支 MV：现解析 mp4（fnval=1 的 durl），交给同一个播放器，但这次是带画面的。
     * 视频页由 AppScaffold 根据 state.playingMv 盖上来。
     */
    fun openMv(mv: MvItem, resign: Boolean = false) {
        // 进 MV 页先把音频暂停，两条播放链路不要叠着响
        controller?.pause()
        update { it.copy(playingMv = mv, mvLoading = true, mvUrl = null) }
        viewModelScope.launch {
            val stream = resolveMvStream(mv, resign)
            if (stream == null) {
                update { it.copy(playingMv = null, mvLoading = false, message = "这支 MV 没取到可播地址") }
                return@launch
            }
            // 视频页自建 ExoPlayer 读的是同一个 PlaybackHeaders 快照，B 站 CDN 才不会 403
            com.yanchi.music.player.PlaybackHeaders.apply(stream.headers)
            mvLastGood = null
            update {
                it.copy(
                    mvUrl = stream.videoUrl,
                    mvAudioUrl = stream.audioUrl,
                    mvQuality = stream.label,
                    mvVariants = stream.variants,
                    mvHeaders = stream.headers,
                    mvLoading = false,
                    // 顺便塞回视频流缓存，滑回去不用再解析
                    videoStreams = if (it.videoStreams.containsKey(mv.id)) it.videoStreams
                    else (it.videoStreams + (mv.id to stream)).let { m ->
                        if (m.size <= 60) m else m.entries.drop(m.size - 60).associate { e -> e.key to e.value }
                    },
                )
            }
            YLog.i("mv", "MV 直链就绪: ${mv.title} (${mv.id})")
        }
    }

    /** 解析一条视频的直链：抖音直接吃 feed 里现签的地址，其余走 B 站 dash */
    private suspend fun resolveMvStream(mv: MvItem, resign: Boolean = false): com.yanchi.music.data.model.MvStream? =
        withContext(Dispatchers.IO) {
            if (mv.sourceId == "douyin") {
                // 缓存里的地址过了有效时间会 403，那就重新拉一次 feed 现签
                if (resign || douyinPlays[mv.id] == null) {
                    val raw = runCatching { com.yanchi.music.core.bridge.HiddenWeb.douyinFeedJson(20) }.getOrNull()
                    if (raw != null) {
                        val r = com.yanchi.music.data.source.douyin.DouyinFeed.parse(raw)
                        r.playUrls.forEach { (k, v) -> douyinPlays[k] = v }
                        YLog.i("douyin", "重新现签 ${r.playUrls.size} 条直链")
                    } else {
                        YLog.w("douyin", "重新现签失败（WebView 没拿到 feed）")
                    }
                }
                douyinPlays[mv.id]?.let { url ->
                    com.yanchi.music.data.model.MvStream(
                        videoUrl = url,
                        audioUrl = null,
                        label = "抖音 H.264",
                        headers = mapOf(
                            "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
                            "Referer" to "https://www.douyin.com/",
                        ),
                    )
                }
            } else {
                // 视频流里已经备好的直链直接用，点进全屏就不用再等一次 playurl
                val hit = if (resign) null else _state.value.videoStreams[mv.id]
                if (hit != null) {
                    YLog.i("mv", "复用视频流直链: ${mv.title} (${hit.label})")
                    hit
                } else {
                    val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
                    bili?.let { src ->
                        runCatching { src.mvStream(mv.id) }.getOrElse {
                            YLog.w("mv", "MV 解析失败 ${mv.title}: ${it.message}")
                            null
                        }
                    }
                }
            }
        }

    /**
     * 视频流里当前这一屏要播，先备好它的直链。
     * 列表里往往是边滑边要，所以结果按 id 缓存，滑回来不再发一次 playurl。
     * B 站每解析一条要 1–2 秒，所以调用方会在滑动时同时预取下一屏。
     */
    fun requestVideoStream(mv: MvItem) {
        val st = _state.value
        if (st.videoStreams.containsKey(mv.id)) return
        // 刚失败过的先别急着再打一遍接口，冷却 30 秒，滑回来会自动再试
        val failedAt = videoStreamFailedAt[mv.id]
        if (failedAt != null && System.currentTimeMillis() - failedAt < 30_000) return
        // 同时最多解析 3 条：B 站 playurl 连着打会被限速，多出来的等下一次翻页再要
        if (videoStreamPending.size >= 3) return
        // 视频流要出画面了，先把后台音乐停掉，两条链路别叠着响
        controller?.pause()
        if (!videoStreamPending.add(mv.id)) return
        viewModelScope.launch {
            val stream = runCatching { resolveMvStream(mv, resign = videoStreamFailedAt.containsKey(mv.id)) }.getOrElse { err ->
                YLog.w("discover", "视频流直链异常 ${mv.title}: ${err.message}")
                null
            }
            videoStreamPending.remove(mv.id)
            if (stream == null) {
                videoStreamFailedAt[mv.id] = System.currentTimeMillis()
                update { it.copy(videoStreamErrors = it.videoStreamErrors + (mv.id to "没取到直链")) }
                YLog.w("discover", "视频流直链没取到 ${mv.title}")
                return@launch
            }
            videoStreamFailedAt.remove(mv.id)
            update {
                // 直链有有效期，缓存只留最近 60 条，别无限涨
                val next = it.videoStreams + (mv.id to stream)
                val trimmed = if (next.size > 60) {
                    next.entries.drop(next.size - 60).associate { e -> e.key to e.value }
                } else {
                    next
                }
                it.copy(videoStreams = trimmed, videoStreamErrors = it.videoStreamErrors - mv.id)
            }
            YLog.i("discover", "视频流直链就绪 ${mv.id} (${stream.label})")
        }
    }

    fun toggleMvBackgroundPlay() {
        update { it.copy(mvBackgroundPlay = !it.mvBackgroundPlay) }
    }

    /** 这屏的直链播不动（403/过期）：从缓存里扔掉并记失败，列表会跳过它 */
    fun markVideoStreamDead(mv: MvItem) {
        videoStreamPending.remove(mv.id)
        videoStreamFailedAt[mv.id] = System.currentTimeMillis()
        update {
            it.copy(
                videoStreams = it.videoStreams - mv.id,
                videoStreamErrors = it.videoStreamErrors + (mv.id to "直链播不动"),
            )
        }
    }

    /** 用户点「重试」：越过 30 秒冷却，强制再解析一次 */
    fun retryVideoStream(mv: MvItem) {
        if (_state.value.videoStreams.containsKey(mv.id)) return
        videoStreamFailedAt.remove(mv.id)
        update { it.copy(videoStreamErrors = it.videoStreamErrors - mv.id) }
        requestVideoStream(mv)
    }

    /** 视频页里切画质：直链都是同一份 dash 里现成的，换 URL 就行，不用再解析一次 */
    fun switchMvQuality(v: com.yanchi.music.data.model.MvVariant) {
        val cur = _state.value
        // 记住切之前那档，新档播不出来就退回它（而不是停在黑屏）
        if (!cur.mvUrl.isNullOrBlank()) {
            mvLastGood = Triple(cur.mvQuality, cur.mvUrl, cur.mvAudioUrl)
        }
        update { it.copy(mvUrl = v.videoUrl, mvAudioUrl = v.audioUrl, mvQuality = v.label) }
        YLog.i("mv", "切画质 -> ${v.label}")
    }

    /** 新画质解码/取流失败后回退：MvPlayerScreen 的 onPlayerError 调它 */
    fun revertMvQuality() {
        val good = mvLastGood ?: return
        mvLastGood = null
        update {
            it.copy(
                mvUrl = good.second,
                mvAudioUrl = good.third,
                mvQuality = good.first,
                message = "这档播不了，已退回 ${good.first}",
            )
        }
        YLog.w("mv", "画质回退 -> ${good.first}")
    }

    // ===================== 发现页：导航条 + 子分类 =====================

    /** 切分类：没拉过就拉首页 */
    fun setDiscoverTab(tab: DiscoverTab) {
        if (_state.value.discoverTab == tab && _state.value.discoverLoadedFor == tab) return
        if (tab == DiscoverTab.RECOMMEND) {
            update { it.copy(discoverTab = tab, discoverLoadedFor = tab) }
            return
        }
        update { it.copy(discoverTab = tab, discoverLoadedFor = null, discoverHasMore = true) }
        loadDiscover(refresh = false)
    }

    /** MV 子分类：推荐 = 音乐区排行榜；其余是站内搜索词（652 号结论见 BilibiliSource.MV_CATS） */
    fun setMvCategory(cat: String) {
        if (_state.value.discoverMvCat == cat) return
        update {
            it.copy(
                discoverMvCat = cat,
                discoverMv = emptyList(),
                discoverMvPage = 0,
                discoverHasMore = true,
                discoverLoading = true,
                discoverError = null,
            )
        }
        viewModelScope.launch {
            val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
            val list = bili?.let {
                runCatching {
                    if (cat == BilibiliSource.MV_RECOMMEND) it.mvFeed(0)
                    else it.searchMvs(cat, page = 1, limit = 30, appendMvSuffix = false)
                }.getOrNull()
            }.orEmpty()
            update {
                it.copy(
                    discoverMv = list,
                    discoverMvPage = 0,
                    discoverLoadedFor = DiscoverTab.MV,
                    discoverHasMore = list.isNotEmpty(),
                    discoverLoading = false,
                    discoverRefreshing = false,
                    discoverError = if (list.isEmpty()) "「$cat」没取到，下拉再试" else null,
                )
            }
            YLog.i("discover", "MV 子分类 $cat -> ${list.size} 条")
        }
    }

    /** 听书子分类：hot = 蜻蜓热销榜，其余传真实分类 id（521 小说 / 531 历史 …） */
    fun setBookCategory(catId: String) {
        if (_state.value.discoverBookCat == catId) return
        update {
            it.copy(
                discoverBookCat = catId,
                discoverBookModules = emptyList(),
                discoverLoading = true,
                discoverHasMore = false,
                discoverError = null,
            )
        }
        viewModelScope.launch {
            val qt = sources.firstOrNull { it.id == "qingting" }
                as? com.yanchi.music.data.source.qingting.QingtingSource
            val modules = qt?.let { src ->
                runCatching {
                    if (catId == "hot") listOf("热销榜" to src.hotBooks())
                    else src.categoryContent(catId)
                }.getOrNull()
            }.orEmpty()
            update {
                it.copy(
                    discoverBookModules = modules,
                    discoverLoadedFor = DiscoverTab.BOOK,
                    discoverLoading = false,
                    discoverRefreshing = false,
                    discoverError = if (modules.isEmpty()) "这个分类没取到内容，下拉再试" else null,
                )
            }
            YLog.i("discover", "听书子分类 $catId -> ${modules.size} 组")
        }
    }

    /** 电台地区/网络台：hot = 热门电台，其余是 radio/filter 里真实的 regionId */
    fun setRadioRegion(regionId: String) {
        if (_state.value.discoverRadioRegion == regionId) return
        update { it.copy(discoverRadioRegion = regionId, discoverRadios = emptyList(), discoverLoading = true) }
        viewModelScope.launch {
            val qt = sources.firstOrNull { it.id == "qingting" }
                as? com.yanchi.music.data.source.qingting.QingtingSource
            val list = qt?.let { src ->
                runCatching {
                    if (regionId == "hot") src.hotRadio() else src.radioByRegion(regionId)
                }.getOrNull()
            }.orEmpty()
            update { it.copy(discoverRadios = list, discoverLoading = false, discoverRefreshing = false) }
            YLog.i("discover", "电台 $regionId -> ${list.size} 个")
        }
    }

    /**
     * 底部导航「视频」这一栏的数据：B 站综合热门先出，抖音那一路在页面里现签 fetch 后并入。
     * 抖音慢，所以不挡 B 站先渲染；拿不到就只是在日志里记一笔。
     */
    fun loadVideo(refresh: Boolean = false) {
        update { it.copy(discoverLoading = !refresh, discoverRefreshing = refresh, discoverError = null) }
        viewModelScope.launch {
            val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
            val list = bili?.let { runCatching { it.videoFeed(0, size = 20) }.getOrNull() }.orEmpty()
            update {
                it.copy(
                    discoverVideo = dedupVideo(list),
                    discoverVideoPage = 0,
                    discoverHasMore = list.isNotEmpty(),
                    discoverLoading = false,
                    discoverRefreshing = false,
                    discoverError = if (list.isEmpty()) "视频流没取到（B 站可能被风控，下拉再试）" else null,
                )
            }
            YLog.i("discover", "视频流首屏 B站 ${list.size} 条")

            val dyRaw = com.yanchi.music.core.bridge.HiddenWeb.douyinFeedJson(20)
            if (dyRaw != null) {
                val r = com.yanchi.music.data.source.douyin.DouyinFeed.parse(dyRaw)
                r.playUrls.forEach { (k, v) -> douyinPlays[k] = v }
                update {
                    it.copy(
                        discoverVideo = dedupVideo(it.discoverVideo + r.items),
                        discoverHasMore = it.discoverVideo.isNotEmpty(),
                    )
                }
                YLog.i("discover", "抖音并入 ${r.items.size} 条")
            } else {
                YLog.w("discover", "抖音 feed 没拿到（WebView 现签失败或没登录）")
            }
        }
    }

    /** 视频流滑到倒数第二条时续页（只有 B 站那一路有翻页） */
    fun loadMoreVideo() {
        val s = _state.value
        if (s.discoverLoading || s.discoverRefreshing || !s.discoverHasMore) return
        update { it.copy(discoverLoading = true) }
        viewModelScope.launch {
            val nextPage = s.discoverVideoPage + 1
            val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
            val more = bili?.let { runCatching { it.videoFeed(nextPage, size = 20) }.getOrNull() }.orEmpty()
            update {
                val merged = dedupVideo(it.discoverVideo + more)
                it.copy(
                    discoverVideo = merged,
                    discoverVideoPage = nextPage,
                    discoverHasMore = merged.size > it.discoverVideo.size,
                    discoverLoading = false,
                )
            }
            YLog.i("discover", "视频流第 $nextPage 页 +${more.size}")
        }
    }

    /** 拉当前分类的首页数据（刷新也走这里，会保留当前子分类） */
    fun loadDiscover(refresh: Boolean) {
        val st = _state.value
        update { it.copy(discoverLoading = !refresh, discoverRefreshing = refresh, discoverError = null) }
        viewModelScope.launch {
            when (st.discoverTab) {
                DiscoverTab.RECOMMEND -> update { it.copy(discoverLoading = false, discoverRefreshing = false) }

                DiscoverTab.MV -> {
                    val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
                    val list = bili?.let {
                        runCatching {
                            if (st.discoverMvCat == BilibiliSource.MV_RECOMMEND) it.mvFeed(0)
                            else it.searchMvs(st.discoverMvCat, page = 1, limit = 30, appendMvSuffix = false)
                        }.getOrNull()
                    }.orEmpty()
                    update {
                        it.copy(
                            discoverMv = list,
                            discoverMvPage = 0,
                            discoverLoadedFor = DiscoverTab.MV,
                            discoverHasMore = list.isNotEmpty(),
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverError = if (list.isEmpty()) "B 站没取到（可能被风控，下拉再试）" else null,
                        )
                    }
                    YLog.i("discover", "MV ${st.discoverMvCat} 首屏 ${list.size} 条")
                }

                DiscoverTab.BOOK -> {
                    val qt = sources.firstOrNull { it.id == "qingting" }
                        as? com.yanchi.music.data.source.qingting.QingtingSource
                    val modules = qt?.let { src ->
                        runCatching {
                            if (st.discoverBookCat == "hot") listOf("热销榜" to src.hotBooks())
                            else src.categoryContent(st.discoverBookCat)
                        }.getOrNull()
                    }.orEmpty()
                    update {
                        it.copy(
                            discoverBookModules = modules,
                            discoverLoadedFor = DiscoverTab.BOOK,
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverError = if (modules.isEmpty()) "蜻蜓这个分类没取到，下拉再试" else null,
                        )
                    }
                    YLog.i("discover", "听书 ${st.discoverBookCat} -> ${modules.size} 组")
                }

                DiscoverTab.RADIO -> {
                    val lz = sources.firstOrNull { it.id == "lizhi" }
                        as? com.yanchi.music.data.source.lizhi.LizhiSource
                    val qt = sources.firstOrNull { it.id == "qingting" }
                        as? com.yanchi.music.data.source.qingting.QingtingSource
                    val hosts = lz?.let { runCatching { it.hostFeed(0, limit = 12) }.getOrNull() }.orEmpty()
                    val regions = qt?.let { runCatching { it.radioRegions() }.getOrNull() }.orEmpty()
                    val radios = qt?.let { runCatching { it.hotRadio() }.getOrNull() }.orEmpty()
                    update {
                        it.copy(
                            discoverHosts = hosts,
                            discoverRadios = radios,
                            discoverRadioRegions = regions,
                            discoverLoadedFor = DiscoverTab.RADIO,
                            discoverHasMore = hosts.isNotEmpty(),
                            discoverLoading = false,
                            discoverRefreshing = false,
                            discoverError = if (hosts.isEmpty() && radios.isEmpty()) "电台没取到，下拉再试" else null,
                        )
                    }
                    YLog.i("discover", "电台：主播 ${hosts.size} / 电台 ${radios.size} / 地区 ${regions.size}")
                }
            }
        }
    }

    /** 滑到底继续加载：MV 续页 / 电台换一批主播。听书的分类内容一次给满 200 条，不续 */
    fun loadMoreDiscover() {
        val s = _state.value
        if (s.discoverLoading || s.discoverRefreshing || !s.discoverHasMore) return
        when (s.discoverTab) {
            DiscoverTab.BOOK, DiscoverTab.RECOMMEND, DiscoverTab.MV -> {
                update { it.copy(discoverHasMore = false) }
                return
            }
            else -> {}
        }
        update { it.copy(discoverLoading = true) }
        viewModelScope.launch {
            when (s.discoverTab) {
                DiscoverTab.MV -> {
                    val nextPage = s.discoverMvPage + 1
                    val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
                    val more = bili?.let {
                        runCatching {
                            if (s.discoverMvCat == BilibiliSource.MV_RECOMMEND) it.mvFeed(nextPage)
                            else it.searchMvs(s.discoverMvCat, page = nextPage + 1, limit = 30, appendMvSuffix = false)
                        }.getOrNull()
                    }.orEmpty()
                    val fresh = more.filter { m -> s.discoverMv.none { it.id == m.id } }
                    update {
                        it.copy(
                            discoverMv = it.discoverMv + fresh,
                            discoverMvPage = nextPage,
                            discoverHasMore = fresh.isNotEmpty(),
                            discoverLoading = false,
                        )
                    }
                    YLog.i("discover", "MV ${s.discoverMvCat} 第 $nextPage 页 +${fresh.size}（原名 ${more.size}）")
                }

                DiscoverTab.RADIO -> {
                    val nextPage = s.discoverHostPage + 1
                    val lz = sources.firstOrNull { it.id == "lizhi" }
                        as? com.yanchi.music.data.source.lizhi.LizhiSource
                    val more = lz?.let { runCatching { it.hostFeed(nextPage, limit = 12) }.getOrNull() }.orEmpty()
                    val fresh = more.filter { h -> s.discoverHosts.none { it.id == h.id } }
                    update {
                        it.copy(
                            discoverHosts = it.discoverHosts + fresh,
                            discoverHostPage = nextPage,
                            discoverHasMore = fresh.isNotEmpty(),
                            discoverLoading = false,
                        )
                    }
                    YLog.i("discover", "主播第 $nextPage 批 +${fresh.size}")
                }

                else -> {}
            }
        }
    }

    /** 视频流去重：同一个视频（id 相同）或同作者同标题，都只留一条 */
    private fun dedupVideo(list: List<MvItem>): List<MvItem> {
        val seenId = HashSet<String>()
        val seenTitle = HashSet<String>()
        return list.filter { m ->
            val t = (m.title.trim() + "|" + m.author.trim()).lowercase()
            if (!seenId.add(m.id)) return@filter false
            if (!seenTitle.add(t)) return@filter false
            true
        }
    }

    /** 关掉 MV 页：视频页会自己 release 播放器，这里只清状态 */
    fun closeMv() {
        update { it.copy(playingMv = null, mvLoading = false, mvUrl = null, mvAudioUrl = null, mvQuality = "") }
    }

    /** 搜索范围：听书 / 电台 / 歌曲，三条线严格分开 */
    private fun activeSources(state: UiState): List<com.yanchi.music.data.source.MusicSource> = when {
        state.bookMode -> sources.filter { it.id == "ximalaya" }
        state.radioMode -> sources.filter { it.id == "lizhi" }
        else -> sources.filter { SourceToggle.isEnabled(it.id) && it.id != "ximalaya" && it.id != "lizhi" }
    }

    /** 音乐人页：点搜索结果里的歌手卡进来。数据走网易云 artist 接口，未登录会回 -462 */
    fun openArtist(artistId: String) {
        update { it.copy(artistLoading = true) }
        viewModelScope.launch {
            val netease = sources.firstOrNull { it.id == "netease" } as? NeteaseSource
            val detail = if (netease != null) {
                runCatching { netease.artistDetail(artistId) }.getOrElse {
                    YLog.w("artist", "音乐人 $artistId 拉取失败: ${it.message}")
                    null
                }
            } else null
            update { it.copy(artistDetail = detail, artistLoading = false) }
            if (detail == null) YLog.w("artist", "音乐人 $artistId 没拿到数据（未登录网易云时接口会 -462）")
        }
    }

    fun closeArtist() {
        update { it.copy(artistDetail = null, artistLoading = false) }
    }

    fun search() {
        val q = _state.value.query.trim()
        if (q.isBlank()) return
        SearchHistory.add(q)
        update {
            it.copy(
                loading = true, message = null, page = 0, hasMore = true, loadingMore = false,
                artists = emptyList(), albums = emptyList(),
            )
        }
        viewModelScope.launch {
            // 音源中心里被关掉的源不参与搜索。听书模式只让音频站出手，
            // 否则「鬼吹灯」这种词会把一堆同名歌搜出来，结果里全是歌不是书
            val active = activeSources(_state.value)
            val outcomes = runCatching {
                coroutineScope {
                    active.map { src ->
                        async(Dispatchers.IO) {
                            runCatching {
                                src.search(q, size = if (src.id == "netease") 20 else 12)
                            }
                        }
                    }.awaitAll()
                }
            }.getOrNull().orEmpty()

            // 异常不能被吞掉：区分「请求失败」与「确实没搜到」，也把原因写进日志
            outcomes.forEachIndexed { i, r ->
                val srcId = active[i].id
                val err = r.exceptionOrNull()
                val n = r.getOrNull()?.size ?: 0
                if (err != null) {
                    YLog.w("search", "$srcId 请求失败: $q", err)
                } else if (n == 0) {
                    YLog.w("search", "$srcId 无结果: $q")
                } else {
                    YLog.i("search", "$srcId -> $n 条: $q")
                }
            }
            val anySuccess = outcomes.any { it.isSuccess }
            val merged = outcomes.mapNotNull { it.getOrNull() }.flatten()
                // 同名同歌手只留前一个，保持网易云优先
                .distinctBy { it.title.trim() + "|" + it.artist.trim() }

            update {
                it.copy(
                    results = merged,
                    loading = false,
                    message = when {
                        merged.isNotEmpty() -> null
                        !anySuccess -> "所有源都请求失败了（网络或接口异常）"
                        else -> "没有搜到结果"
                    },
                )
            }
            fillMissingDurations(merged)

            // 综合页分区：音乐走网易云歌手/专辑；听书走喜马拉雅专辑；电台没有歌手/专辑分区
            if (_state.value.videoMode) {
                val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
                val videos = if (bili != null) {
                    runCatching { bili.searchMvs(q, 18, appendMvSuffix = false) }.getOrDefault(emptyList())
                } else emptyList()
                update { it.copy(artists = emptyList(), albums = emptyList(), videoItems = videos) }
                YLog.i("search", "视频: ${videos.size} 条: $q")
            } else if (_state.value.mvMode) {
                val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
                val mvs = if (bili != null) {
                    runCatching { bili.searchMvs(q, 12) }.getOrDefault(emptyList())
                } else emptyList()
                update { it.copy(artists = emptyList(), albums = emptyList(), mvItems = mvs) }
                YLog.i("search", "MV: ${mvs.size} 支: $q")
            } else if (_state.value.radioMode) {
                // 电台没有「专辑」，但每个 voice 都带主播信息，主播就等于电台专辑
                val lz = sources.firstOrNull { it.id == "lizhi" }
                    as? com.yanchi.music.data.source.lizhi.LizhiSource
                val hosts = if (lz != null) {
                    runCatching { lz.searchHosts(q, 6) }.getOrDefault(emptyList())
                } else emptyList()
                // 蜻蜓的频道卡（有声书 / 播客专辑），和荔枝主播一起摆在电台这一栏
                val qt = sources.firstOrNull { it.id == "qingting" }
                    as? com.yanchi.music.data.source.qingting.QingtingSource
                val qtChannels = if (qt != null) {
                    runCatching { qt.searchChannels(q, 6) }.getOrDefault(emptyList())
                } else emptyList()
                update { it.copy(artists = emptyList(), albums = hosts + qtChannels) }
                YLog.i("search", "电台卡: 主播 ${hosts.size} / 蜻蜓频道 ${qtChannels.size}: $q")
            } else if (_state.value.bookMode) {
                val xm = sources.firstOrNull { it.id == "ximalaya" } as? com.yanchi.music.data.source.ximalaya.XimalayaSource
                val bookAlbums = if (xm != null) {
                    runCatching { xm.searchAlbums(q, 6) }.getOrDefault(emptyList())
                } else emptyList()
                // 蜻蜓也有大量有声书频道，一并放进听书这一栏
                val qt = sources.firstOrNull { it.id == "qingting" }
                    as? com.yanchi.music.data.source.qingting.QingtingSource
                val qtChannels = if (qt != null) {
                    runCatching { qt.searchChannels(q, 6) }.getOrDefault(emptyList())
                } else emptyList()
                update { it.copy(artists = emptyList(), albums = bookAlbums + qtChannels) }
                YLog.i("search", "听书专辑: 喜马 ${bookAlbums.size} / 蜻蜓 ${qtChannels.size}: $q")
            } else {
                val netease = sources.firstOrNull { it.id == "netease" } as? NeteaseSource
                if (netease != null) {
                    coroutineScope {
                        val artistsJob = async(Dispatchers.IO) {
                            runCatching { netease.searchArtists(q, 6) }.getOrDefault(emptyList())
                        }
                        val albumsJob = async(Dispatchers.IO) {
                            runCatching { netease.searchAlbums(q, 6) }.getOrDefault(emptyList())
                        }
                        val artists = artistsJob.await()
                        val albums = albumsJob.await()
                        val bili = sources.firstOrNull { it.id == "bilibili" } as? BilibiliSource
                        val mvs = if (bili != null) {
                            runCatching { bili.searchMvs(q, 6) }.getOrDefault(emptyList())
                        } else emptyList()
                        update { it.copy(artists = artists, albums = albums, mvItems = mvs) }
                        YLog.i("search", "分区: 歌手 ${artists.size} / 专辑 ${albums.size} / MV ${mvs.size}: $q")
                    }
                }
            }
        }
    }

    /** 搜索结果翻页：各源同一关键词的下一页，去重后追加到列表尾部 */
    fun loadMore() {
        val st = _state.value
        if (st.loading || st.loadingMore || !st.hasMore) return
        val q = st.query.trim()
        if (q.isBlank()) return
        val next = st.page + 1
        update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            val active = activeSources(st)
            val outcomes = runCatching {
                coroutineScope {
                    active.map { src ->
                        async(Dispatchers.IO) {
                            runCatching { src.search(q, page = next, size = 12) }
                        }
                    }.awaitAll()
                }
            }.getOrNull().orEmpty()

            val got = outcomes.mapNotNull { it.getOrNull() }.flatten()
            val seen = _state.value.results.map { it.title.trim() + "|" + it.artist.trim() }.toSet()
            val fresh = got
                .distinctBy { it.title.trim() + "|" + it.artist.trim() }
                .filter { (it.title.trim() + "|" + it.artist.trim()) !in seen }
            val exhausted = got.isEmpty() || fresh.isEmpty()
            YLog.i("search", "翻到第 ${next + 1} 页: 取回 ${got.size} 条, 新增 ${fresh.size} 条${if (exhausted) "（没有更多了）" else ""}")
            update {
                it.copy(
                    results = it.results + fresh,
                    loadingMore = false,
                    page = next,
                    hasMore = !exhausted,
                )
            }
            if (fresh.isNotEmpty()) fillMissingDurations(fresh)
        }
    }

    /**
     * 咪咕的列表接口不带时长，只能一首一首查详情。这里丢到后台按 4 条并发补，
     * 补到一条刷一条，列表先出来、时长随后填上，不阻塞搜索。
     */
    private fun fillMissingDurations(list: List<Song>) {
        // 按源配额补：mitu/buguyy 要现解析才能反推时长，全量补会把搜索后的网络占满
        val missing = list.filter { it.durationMs <= 0L }
            .groupBy { it.sourceId }
            .flatMap { (_, songs) -> songs.take(12) }
        if (missing.isEmpty()) return
        viewModelScope.launch {
            missing.chunked(4).forEach { chunk ->
                chunk.map { song ->
                    async(Dispatchers.IO) {
                        val source = SourceRegistry.byId(song.sourceId) ?: return@async null
                        val result = runCatching { source.enrichDuration(song) }
                        val dur = result.getOrNull()
                        if (result.isFailure) {
                            YLog.w("duration", "${song.sourceId}/${song.extra} 补时长失败", result.exceptionOrNull())
                        } else {
                            YLog.i("duration", "${song.sourceId}/${song.extra} -> $dur")
                        }
                        val ms = result.getOrNull() ?: return@async null
                        Triple(song.sourceId, song.id, ms)
                    }
                }.awaitAll().filterNotNull().forEach { (sourceId, id, ms) ->
                    update { st ->
                        st.copy(
                            results = st.results.map {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                            queue = st.queue.map {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                            current = st.current?.let {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                        )
                    }
                }
            }
        }
    }

    /** 按给定列表当队列播放（专辑页 / 歌单页用，不把搜索结果的队列搅进来） */
    fun playFrom(list: List<Song>, song: Song, title: String? = null, cover: String? = null) {
        if (list.isEmpty()) {
            play(song)
            return
        }
        val idx = list.indexOfFirst { it.sourceId == song.sourceId && it.id == song.id }.coerceAtLeast(0)
        setQueueMeta(title, cover)
        load(list, idx)
    }

    /** 播放全部 */
    fun playAll(list: List<Song>, title: String? = null, cover: String? = null) {
        if (list.isNotEmpty()) {
            setQueueMeta(title, cover)
            load(list, 0)
        }
    }

    private var hotJob: Job? = null

    /**
     * 进音乐页时自动铺一份热歌榜并开播。
     * 只在这种情况下动手：播放台是空的、没有正在拉的请求、上一轮不是失败态。
     * 失败态不自动重试——每次切页都打一次网络，失败源会被反复打。
     */
    fun ensureHotQueue() {
        if (hotJob?.isActive == true) return
        val s = _state.value
        if (s.current != null || s.queue.isNotEmpty()) return
        if (s.hotStatus == 2) return
        hotJob = viewModelScope.launch {
            update { it.copy(hotStatus = 1) }
            val hit = com.yanchi.music.data.discover.HotSongs.load(getApplication())
            if (hit == null || hit.songs.isEmpty()) {
                YLog.w("hot", "音乐页热歌没拉到")
                update { it.copy(hotStatus = 2) }
                return@launch
            }
            update { it.copy(hotStatus = 0) }
            setQueueMeta(hit.title, hit.coverUrl)
            load(hit.songs, 0)
            YLog.i("hot", "音乐页已铺 ${hit.songs.size} 首热歌并开播")
        }
    }

    /** 空态卡片上点重试：把失败标记清掉再拉一次 */
    fun retryHotQueue() {
        update { it.copy(hotStatus = 0) }
        hotJob = null
        ensureHotQueue()
    }

    /** 随机播放：先打散再从头放 */
    fun shuffleAll(list: List<Song>, title: String? = null, cover: String? = null) {
        if (list.isNotEmpty()) {
            setQueueMeta(title, cover)
            load(list.shuffled(), 0)
        }
    }

    /** 记录队列出处（专辑名/封面、歌单名/封面）。为 null 表示回到「单曲/搜索结果」 */
    fun setQueueMeta(title: String?, cover: String?) {
        if (_state.value.queueTitle == title && _state.value.queueCover == cover) return
        update { it.copy(queueTitle = title, queueCover = cover) }
    }

    /** 搜索结果即播放队列，点哪首从哪首开始，上一首/下一首在队列内走 */
    fun play(song: Song) {
        // 从搜索/榜单点播时按源补一个类型，蜻蜓这种既听书又电台的保持当前上下文
        val kind = when (song.sourceId) {
            "lrts", "ximalaya" -> "audiobook"
            "lizhi" -> "radio"
            "bilibili", "douyin" -> "video"
            else -> _state.value.queueKind
        }
        update { it.copy(queueKind = kind) }
        val list = _state.value.results.takeIf { it.isNotEmpty() } ?: listOf(song)
        val idx = list.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: 0
        // 从搜索结果点播就不再是「某张专辑在播」，封面回到单曲自己
        setQueueMeta(null, null)
        load(list, idx)
    }

    /** 「下一首」按钮：插到当前曲目后面，不打断正在放的这首 */
    fun enqueueNext(song: Song) {
        val s = _state.value
        if (s.queue.isEmpty()) {
            load(listOf(song), 0)
            return
        }
        val at = (s.queueIndex + 1).coerceIn(0, s.queue.size)
        val newQueue = s.queue.toMutableList().also { it.add(at, song) }
        update { it.copy(queue = newQueue) }
        PlayQueueState.update(newQueue, s.queueIndex, next = { next() }, prev = { prev() })
        YLog.i("queue", "插入下一首「${song.title}」@ $at")
    }

    /** 扫一遍本机音频库，写进 state 供本地音乐页展示 */
    fun refreshLocal() {
        if (_state.value.localLoading) return
        val ctx = getApplication<Application>()
        update { it.copy(localLoading = true) }
        viewModelScope.launch {
            if (!LocalLibrary.hasPermission(ctx)) {
                YLog.w("local", "没有读取音频权限，跳过扫描")
                update { it.copy(localLoading = false, localPermission = false) }
                return@launch
            }
            val songs = runCatching { LocalLibrary.scan(ctx) }.getOrElse {
                YLog.e("local", "本地扫描异常", it)
                emptyList()
            }
            update {
                it.copy(localSongs = songs, localLoading = false, localPermission = true)
            }
        }
    }

    /** 本地列表点第 index 首，队列就是整个本地列表 */
    fun playLocalAt(index: Int) {
        val list = _state.value.localSongs
        if (index in list.indices) load(list, index)
    }

    /** 从系统「打开音频」进来的单个文件 */
    fun playLocalUri(uri: Uri) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val song = LocalLibrary.songFromUri(ctx, uri) ?: run {
                update { it.copy(message = "这个文件读不出来") }
                return@launch
            }
            update { it.copy(localPermission = LocalLibrary.hasPermission(ctx)) }
            load(listOf(song), 0)
        }
    }

    fun next() {
        val s = _state.value
        if (s.queue.isEmpty()) return
        val target = if (s.repeatMode == 2) randomOtherIndex(s.queue.size, s.queueIndex)
        else s.queueIndex + 1
        if (target in s.queue.indices) {
            load(s.queue, target)
            return
        }
        // 到队尾了不是停住，补一批推荐接着播
        extendThenPlay()
    }

    private var extending = false

    /** 队列只剩 6 首以内就顺手补一批推荐（去重），顺序播放不断档 */
    private fun maybeExtendQueue() {
        if (extending) return
        val s = _state.value
        if (s.queue.isEmpty() || s.queueIndex < 0) return
        if (s.current?.sourceId != "netease") return
        if (s.queue.size - s.queueIndex > 6) return
        extending = true
        viewModelScope.launch {
            val have = _state.value.queue.map { it.id }.toSet()
            val add = freshSongs(have)
            extending = false
            val st = _state.value
            if (add.isEmpty() || st.queue.isEmpty()) return@launch
            val newQueue = st.queue + add
            update { it.copy(queue = newQueue) }
            PlayQueueState.update(newQueue, st.queueIndex, next = { next() }, prev = { prev() })
            YLog.i("queue", "队列补 ${add.size} 首推荐，共 ${newQueue.size} 首")
        }
    }

    /** 从推荐池里挑队列还没有的歌；每轮换一个榜，凑够 8 首就停，最多 4 轮 */
    private suspend fun freshSongs(exclude: Set<String>): List<Song> {
        val got = LinkedHashSet<String>()
        val out = mutableListOf<Song>()
        repeat(4) {
            if (out.size >= 8) return out
            Recommend.load(20).forEach { s ->
                if (s.id !in exclude && got.add(s.id)) out.add(s)
            }
        }
        if (out.isEmpty()) YLog.w("queue", "四轮推荐都和队列重复，先不补")
        return out
    }

    /** 播到最后一首：补一批推荐，成功就直接接着播新补的第一首 */
    private fun extendThenPlay() {
        if (extending) return
        val s = _state.value
        if (s.current?.sourceId != "netease") {
            YLog.i("queue", "到队尾，当前不是网易云源，不补推荐")
            return
        }
        extending = true
        viewModelScope.launch {
            val have = _state.value.queue.map { it.id }.toSet()
            val add = freshSongs(have)
            extending = false
            val st = _state.value
            if (add.isEmpty()) {
                YLog.w("queue", "队尾补推荐没拿到新歌，停在最后一首")
                return@launch
            }
            val newQueue = st.queue + add
            YLog.i("queue", "队尾补 ${add.size} 首推荐，接着播")
            load(newQueue, (st.queueIndex + 1).coerceIn(0, newQueue.size - 1))
        }
    }

    /** 随机模式下「下一首」要真的换一首，不能原地重复 */
    private fun randomOtherIndex(size: Int, current: Int): Int {
        if (size <= 1) return current
        var i = current
        while (i == current) i = kotlin.random.Random.nextInt(size)
        return i
    }

    fun setQuality(q: Quality) {
        if (q == _state.value.quality) return
        com.yanchi.music.data.local.PlaybackPrefs.setQuality(q)
        update { it.copy(quality = q) }
        YLog.i("player", "切换音质 -> ${q.label}")
        val s = _state.value
        val cur = s.current ?: return
        // 本地文件没有音质档位，只改设置、不重载
        if (cur.sourceId == "local") return
        val durNow = s.durationMs.takeIf { it > 0 } ?: cur.durationMs
        seekAfterReload = if (durNow > 0) s.positionMs.coerceIn(0L, durNow) else s.positionMs
        load(s.queue.ifEmpty { listOf(cur) }, s.queueIndex.coerceAtLeast(0))
    }

    fun cycleRepeatMode() {
        val next = (_state.value.repeatMode + 1) % 3
        update { it.copy(repeatMode = next) }
        YLog.i("player", "播放模式 -> $next（0顺序/1单曲/2随机）")
    }

    /** 从队列里直接点某一首（音乐页的播放列表用） */
    fun playInQueue(index: Int) {
        val s = _state.value
        if (index in s.queue.indices) load(s.queue, index)
    }

    fun prev() {
        val s = _state.value
        if (s.queue.isEmpty()) return
        val target = if (s.repeatMode == 2) randomOtherIndex(s.queue.size, s.queueIndex)
        else s.queueIndex - 1
        if (target in s.queue.indices) load(s.queue, target)
    }

    private var seekAfterReload: Long = -1L
    private var seekGraceUntil: Long = 0L
    /** 刚发出的 seek 目标；播放器还没真的挪过去之前，别用旧位置把 UI 打回去 */
    private var pendingSeek: Long = -1L
    private var pendingSeekAt: Long = 0L

    private fun load(queue: List<Song>, index: Int) {
        val song = queue.getOrNull(index) ?: return
        // 换曲/重载时把上一首的 seek 记录全部作废：否则 ticker 会拿旧位置压到新曲上，
        // 表现成「4:43 / 3:57」这种时长越界、进度条直接拉满的怪状态
        pendingSeek = -1L
        pendingSeekAt = 0L
        seekGraceUntil = 0L
        update {
            it.copy(
                resolvingId = song.id,
                message = null,
                queue = queue,
                queueIndex = index,
            )
        }
        // 同步给 MediaSession 一侧，通知卡才会出现「下一首」，点它走这里的解析链路
        PlayQueueState.update(queue, index, next = { next() }, prev = { prev() })
        // 快播到队尾时提前补推荐，别等到断档才去请求
        maybeExtendQueue()
        viewModelScope.launch {
            val (resolved, failures) = resolveWithFallback(song)
            if (resolved == null) {
                update {
                    it.copy(
                        resolvingId = null,
                        message = failureMessage(song, failures),
                    )
                }
                // ticker 在 ENDED 分支退出过，这里要重新拉起来，否则界面时间会冻住
                startTicker()
                return@launch
            }
            val (matchedRaw, info) = resolved
            val ctx = getApplication<Application>()
            // 源没给封面（夸克分享包、电台、部分 CMS 站）时，按「歌名 + 歌手」补一张真实封面：
            // 不补就会在播放页和通知卡上出现一整块黑方块。补到后顺手写回历史，
            // 下次进「最近播放」也不用再解析一遍。补不到就保持空，界面走占位图。
            var matched = matchedRaw
            if (matched.coverUrl.isNullOrBlank()) {
                // 先问曲目自己那个源（音乐库这类要按 pic_id 现取），它给不出再借用网易云搜索
                val own = runCatching {
                    SourceRegistry.byId(matched.sourceId)?.cover(matched)
                }.getOrNull()
                val filled = own ?: runCatching {
                    com.yanchi.music.core.net.CoverResolver.resolve(ctx, matched.title, matched.artist)
                }.getOrNull()
                if (!filled.isNullOrBlank()) {
                    matched = matched.copy(coverUrl = filled)
                    runCatching {
                        com.yanchi.music.data.local.PlayHistory.updateCover(ctx, matched.sourceId, matched.id, filled)
                    }
                } else {
                    YLog.i("cover", "没补到封面 ${matched.title.take(30)} / ${matched.artist.take(20)}")
                }
            }
            val c = withContext(Dispatchers.Main) { PlayerHolder.controller(ctx) }
            controller = c
            // 通知卡要的是本地图：网络 URL 它不会自己去下
            val artwork = com.yanchi.music.core.net.ArtworkCache.ensure(ctx, matched.coverUrl)
            PlayerHolder.play(c, info.url, matched.title, matched.artist, matched.coverUrl, info.headers, artwork)
            // 切音质时保持播放位置，不让用户从头再听。
            // 这里不再比较 id：跨源命中时 matched 的 id 和原曲不同，一比就把续播吞了
            val resumeAt = seekAfterReload
            var resumedPosition = 0L
            if (resumeAt > 0) {
                // 新流的时长可能比旧档短（各档时长不完全一致），必须夹在真实时长里，
                // 否则 seekTo 会越过结尾，界面出现「位置 > 时长」的错乱
                val realDur = c.duration.takeIf { it > 0 } ?: matched.durationMs
                val safe = if (realDur > 0) resumeAt.coerceIn(0L, realDur) else resumeAt
                c.seekTo(safe)
                // ticker 每 500ms 用播放器真实位置覆盖界面，刚换流时真实位置还是 0，
                // 光 seek 会被它立刻盖回 0:00，看起来就是「切个音质歌从头开始了」
                pendingSeek = safe
                pendingSeekAt = System.currentTimeMillis()
                seekAfterReload = -1L
                resumedPosition = safe
            }
            update {
                it.copy(
                    current = matched,
                    currentQuality = info.quality,
                    resolvingId = null,
                    isPlaying = true,
                    positionMs = resumedPosition,
                    durationMs = if (c.duration > 0) c.duration else matched.durationMs,
                    message = when {
                        matched.sourceId != song.sourceId ->
                            "已切到${SourceRegistry.byId(matched.sourceId)?.displayName ?: matched.sourceId}播放"
                        // 请求的档位拿不到时必须说话：否则用户点了「无损」、
                        // 界面还显示「标准」，看起来就是切换没反应
                        info.quality != _state.value.quality ->
                            "《${song.title}》没有${_state.value.quality.label}档，已用${info.quality.label}播放"
                        else -> null
                    },
                )
            }
            startTicker()
            loadLyrics(matched)
        }
    }

    /**
     * 歌词只对当前曲目取，且跟随曲目切换重新拉。拿不到就留空，界面自动隐藏歌词入口。
     * 目前网易云、咪咕有歌词实现，酷我返回 null。
     */
    private fun loadLyrics(song: Song) {
        lyricJob?.cancel()
        update { it.copy(lyrics = emptyList(), lyricsLoading = true) }
        lyricJob = viewModelScope.launch {
            val raw = fetchLyricWithFallback(song)
            val lines = withContext(Dispatchers.Default) { LrcParser.parse(raw) }
            if (raw.isNullOrBlank()) {
                YLog.w("lyric", "${song.sourceId}/${song.id} 没有拿到歌词")
            } else if (lines.isEmpty()) {
                YLog.w("lyric", "${song.sourceId}/${song.id} 拿到 ${raw.length} 字符但解析不出时间戳")
            } else {
                YLog.i("lyric", "${song.sourceId}/${song.id} -> ${raw.length} 字符, ${lines.size} 行")
            }
            update { it.copy(lyrics = lines, lyricsLoading = false) }
        }
    }

    /**
     * 歌词：先问曲目自己的源；它没有（酷我、B站、Audius 都不给）就拿「歌名 + 歌手」
     * 去别的源找同名曲借歌词——这才是「酷我播的歌也有歌词」的关键。
     */
    private suspend fun fetchLyricWithFallback(song: Song): String? {
        SourceRegistry.byId(song.sourceId)?.let { src ->
            val own = runCatching { src.lyric(song) }.getOrNull()
            if (!own.isNullOrBlank() && own.contains("[0")) {
                YLog.i("lyric", "${src.id} 本源歌词命中: ${song.title}")
                return own
            }
        }
        for (src in sources.filter { it.id != song.sourceId }) {
            val candidates = runCatching {
                src.search("${song.title} ${song.artist}".trim(), size = 3)
            }.getOrDefault(emptyList())
            val match = candidates.firstOrNull {
                val t = it.title.trim()
                t == song.title.trim() || t.startsWith(song.title.trim())
            } ?: continue
            val lrc = runCatching { src.lyric(match) }.getOrNull()
            if (!lrc.isNullOrBlank() && lrc.contains("[0")) {
                YLog.i("lyric", "跨源借歌词 ${src.id}: ${match.title} / ${match.artist}")
                return lrc
            }
        }
        return null
    }

    /**
     * 先按曲目自己的源解析；拿不到再拿「歌名 + 歌手」去其它源搜同款。
     * 换源必须精确匹配歌名，绝不静默播成另一首歌。
     */
    /**
     * 一条曲子的取流：先本源，再跨源。
     *
     * 返回值后半段是**每个源为什么没成**——这决定了失败时界面该说「需要登录」还是「网络不通」。
     * 没有这段信息，用户只能看到「在所有源都不可用」，然后不知道下一步该干什么。
     */
    private suspend fun resolveWithFallback(song: Song): Pair<Pair<Song, StreamInfo>?, List<ResolveFailure>> {
        val preferred = _state.value.quality
        val failures = mutableListOf<ResolveFailure>()
        val primary = SourceRegistry.byId(song.sourceId)
        primary?.let { src ->
            val r = runCatching { src.resolveStream(song, preferred) }
            r.getOrNull()?.let {
                YLog.i("stream", "${src.id} 本源直链 OK: ${it.url.take(80)}")
                return (song to it) to failures
            }
            YLog.w("stream", "${src.id} 本源取流失败，转跨源: ${song.title}", r.exceptionOrNull())
            failures += ResolveFailure(src.id, src.displayName, classifyFailure(src.id, r.exceptionOrNull()))
        }
        for (src in sources.filter { it.id != song.sourceId }) {
            val candidates = runCatching {
                src.search("${song.title} ${song.artist}".trim(), size = 5)
            }.getOrDefault(emptyList())
            val match = candidates.firstOrNull { it.title.trim() == song.title.trim() }
                ?: candidates.firstOrNull {
                    song.title.length >= 2 && it.title.contains(song.title.take(4))
                }
                ?: continue
            val r = runCatching { src.resolveStream(match, preferred) }
            val info = r.getOrNull()
            if (info == null) {
                YLog.w("stream", "跨源 ${src.id} 也取不到: ${match.title}", r.exceptionOrNull())
                failures += ResolveFailure(src.id, src.displayName, classifyFailure(src.id, r.exceptionOrNull()))
                continue
            }
            YLog.i("stream", "跨源命中 ${src.id}: ${match.title} / ${match.artist}")
            return (match to info) to failures
        }
        return null to failures
    }

    /**
     * 判断一个源为什么没取到流。
     *
     * 顺序很重要：先看异常类型（能确定是网络问题就别怪账号），再判断登录态，
     * 最后才落到「登录了还给不出 = 需要会员」。全部是近似判断，所以只在提示文案里用，
     * 不参与「这首歌到底能不能播」的结论——那个结论只认真正拿到的直链。
     */
    private fun classifyFailure(sourceId: String, err: Throwable?): ResolveFailReason {
        val rootCause = generateSequence(err) { it.cause }.lastOrNull() ?: err
        if (rootCause is java.net.SocketTimeoutException) return ResolveFailReason.TIMEOUT
        if (rootCause is java.net.UnknownHostException) return ResolveFailReason.NETWORK
        if (rootCause is java.net.ConnectException) return ResolveFailReason.NETWORK
        val message = (rootCause?.message ?: err?.message ?: "").lowercase()
        // 源自己明确的「要账号」信号，比猜登录态准
        if (message.contains("need-login")) return ResolveFailReason.NEED_LOGIN
        if (message.contains("502") || message.contains("503") || message.contains("connection reset") ||
            message.contains("failed to connect") || message.contains("timeout")
        ) return if (message.contains("timeout")) ResolveFailReason.TIMEOUT else ResolveFailReason.NETWORK

        val spec = LoginSpecs.byId(sourceId)
        if (spec != null) {
            val logged = spec.requiredKeys.any { AuthHeaders.contains(spec.cookieHost, it) }
            if (!logged) return ResolveFailReason.NEED_LOGIN
            return ResolveFailReason.NEED_VIP
        }
        return if (err == null) ResolveFailReason.EMPTY else ResolveFailReason.UNKNOWN
    }

    /** 失败时给一句人话：说清是登录、会员还是网络，别只丢「不可用」 */
    private fun failureMessage(song: Song, failures: List<ResolveFailure>): String {
        if (failures.isEmpty()) return "《${song.title}》没有源能取到流"
        val login = failures.filter { it.reason == ResolveFailReason.NEED_LOGIN }
        val vip = failures.filter { it.reason == ResolveFailReason.NEED_VIP }
        val net = failures.filter { it.reason == ResolveFailReason.TIMEOUT || it.reason == ResolveFailReason.NETWORK }
        val names = { list: List<ResolveFailure> -> list.map { it.sourceName }.distinct().take(3).joinToString("、") }
        return when {
            login.size == failures.size ->
                "《${song.title}》需要登录：${names(login)}。去音源中心登录后可解锁"
            net.size == failures.size ->
                "《${song.title}》没取到流：${names(net)} 超时或网络不通"
            vip.isNotEmpty() && (login.isEmpty() && net.isEmpty()) ->
                "《${song.title}》需要会员：${names(vip)} 已登录但没有该曲授权"
            else -> "《${song.title}》在所有源都不可用（" +
                failures.map { "${it.sourceName}:${it.reason.label}" }.distinct().take(4).joinToString("，") + "）"
        }
    }

    fun togglePlay() {
        val c = controller ?: return
        // 播到结尾后再点播放，必须先回开头，否则播放器停在 ENDED 上不会有任何反应
        if (c.playbackState == androidx.media3.common.Player.STATE_ENDED) {
            c.seekTo(0)
            c.play()
            return
        }
        if (c.isPlaying) c.pause() else c.play()
    }

    fun seekTo(fraction: Float) {
        val c = controller ?: return
        val dur = c.duration.takeIf { it > 0 } ?: _state.value.durationMs
        if (dur > 0) {
            // 这里以前写成 coerceIn(0f, 1f)：毫秒值被当成 fraction 截成 1ms，
            // 于是任何拖动都表现成「从头开始播」—— 就是那个进度条归零的 bug。
            // 另外不能拖到最尾：贴住 duration 会让播放器立刻 ENDED，顺带把队列推进到下一首
            val upper = (dur - 2000L).coerceAtLeast(0L)
            val target = (dur.toDouble() * fraction).toLong().coerceIn(0L, upper)
            seekGraceUntil = System.currentTimeMillis() + 2000L
            YLog.i("player", "seek -> ${target}ms (fraction=${"%.3f".format(fraction)}) c.dur=${c.duration} stateDur=${_state.value.durationMs} songDur=${_state.value.current?.durationMs}")
            // 先把 UI 的时间与进度条挪到目标点，再去驱动播放器：
            // 否则要等下一次 500ms ticker 采样，松手瞬间会看到进度条「弹回原位」再跳过去
            update { it.copy(positionMs = target) }
            pendingSeek = target
            pendingSeekAt = System.currentTimeMillis()
            c.seekTo(target)
        }
    }

    fun expandPlayer(expanded: Boolean) = update { it.copy(playerExpanded = expanded) }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (true) {
                val c = controller ?: break
                // 每首歌都是独立的 MediaItem，播放器自己不会跨曲目走，播完必须由这里推进队列
                if (c.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    val s = _state.value
                    // 刚拖过进度条时不要立刻当成「播完」：拖到尾部会瞬间 ENDED，
                    // 以前这里每 500ms 触发一次 next()，于是拖一下能连跳好几首
                    if (System.currentTimeMillis() < seekGraceUntil) {
                        delay(500)
                        continue
                    }
                    when (s.repeatMode) {
                        1 -> { // 单曲循环：回到开头原地重播
                            c.seekTo(0)
                            c.play()
                            update { it.copy(positionMs = 0L) }
                            delay(200)
                            continue
                        }
                        // 顺序/随机都交给 next()，然后退出本循环：
                        // 新曲的 load() 会重建 ticker，不会在旧曲的 ENDED 上重复推进
                        else -> if (s.repeatMode == 2 || s.queueIndex + 1 < s.queue.size) {
                            viewModelScope.launch { next() }
                            break
                        } else {
                            update { it.copy(isPlaying = false, positionMs = it.durationMs) }
                            break
                        }
                    }
                }
                val dur = c.duration
                update {
                    val cur = it.current
                    val needPatch = dur > 0 && cur != null && cur.durationMs <= 0
                    val patched = if (needPatch) cur!!.copy(durationMs = dur) else cur
                    val real = c.currentPosition.coerceAtLeast(0)
                    val seekPending = pendingSeek >= 0 &&
                        System.currentTimeMillis() - pendingSeekAt < 3000 &&
                        kotlin.math.abs(real - pendingSeek) > 1500
                    // 位置必须夹在时长内：seek 目标跨曲残留、流时长变化都会让界面显示越界时间
                    val durForClamp = if (dur > 0) dur else it.durationMs
                    val pos = (if (seekPending) pendingSeek else real)
                        .coerceAtLeast(0L)
                        .let { p -> if (durForClamp > 0) p.coerceAtMost(durForClamp) else p }
                    it.copy(
                        isPlaying = c.isPlaying,
                        // seek 还没落地（缓冲中）时先按住目标位置，否则进度条会弹回旧点再跳过去
                        positionMs = pos,
                        // 时长未知时保留曲目元数据里的时长，避免进度条与时间跳成 0:00
                        durationMs = if (dur > 0) dur else it.durationMs,
                        current = patched,
                        // 播放器一拿到真实时长就回写到列表/队列，列表里的 --:-- 跟着消失
                        results = if (needPatch) it.results.map { s ->
                            if (s.sourceId == cur!!.sourceId && s.id == cur.id) s.copy(durationMs = dur) else s
                        } else it.results,
                        queue = if (needPatch) it.queue.map { s ->
                            if (s.sourceId == cur!!.sourceId && s.id == cur.id) s.copy(durationMs = dur) else s
                        } else it.queue,
                    )
                }
                if (pendingSeek >= 0 && System.currentTimeMillis() - pendingSeekAt >= 3000) pendingSeek = -1L
                delay(500)
            }
        }
    }

    override fun onCleared() {
        ticker?.cancel()
        lyricJob?.cancel()
        super.onCleared()
    }
}
