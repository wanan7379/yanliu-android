package com.yanchi.music.ui.video

import com.yanchi.music.core.bus.Bus
import com.yanchi.music.core.bus.Topic
import com.yanchi.music.core.bus.VideoFeedPayload
import com.yanchi.music.core.bus.VideoStreamPayload
import com.yanchi.music.core.coroutines.io
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.source.bilibili.BilibiliSource
import com.yanchi.music.ui.Notice
import com.yanchi.music.ui.NoticeKind
import com.yanchi.music.ui.UiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 视频域（MV / 视频流 / 评论弹幕 / 直链缓存 / 播放进度）。
 *
 * 从 MusicViewModel 里整块搬出来的，搬的时候只做三件事：
 * 1. 状态读写改成注入的 read() / write() —— 状态还是那一个 UiState，不另开快照；
 * 2. viewModelScope 换成注入的 scope（生命周期仍跟 ViewModel 走）；
 * 3. controller?.pause() 换成 pausePlayer()：视频域只负责「我要播视频了，音乐先停」，
 *    不直接伸手去碰播放器实例。
 *
 * 所有对外方法原名保留，MusicViewModel 里留一层薄转发，调用点一个都不用改。
 * 这里不允许再出现「自己维护一份视频状态」的字段：状态只有 UiState 一份。
 */
class VideoController(
    private val scope: CoroutineScope,
    private val read: () -> UiState,
    private val write: ((UiState) -> UiState) -> Unit,
    private val pausePlayer: () -> Unit,
    private val bili: () -> BilibiliSource?,
    private val prefs: android.content.SharedPreferences,
    private val ctx: () -> android.content.Context,
) {

    /** 抖音 feed 里每条视频的 H.264 直链（签名 URL，拿到就能直接播） */
    private val douyinPlays = HashMap<String, String>()

    /** 视频流列表里当前屏的直链缓存（id -> 直链），滑回来不用重解析 */
    private val videoStreamPending = java.util.Collections.synchronizedSet(HashSet<String>())

    /** 失败过的视频 id -> 失败时刻，防止在列表里反复重试同一条 */
    private val videoStreamFailedAt = java.util.Collections.synchronizedMap(HashMap<String, Long>())


    /** 切画质前那一档（quality, videoUrl, audioUrl），新档失败就回退 */
    private var mvLastGood: Triple<String, String, String?>? = null

    // ==== 视频域（MV / 视频流 / 评论弹幕 / 视频播放设置）====

    /** 当前这条 MV 的 (可用地址, 备用音轨)，失败切节点时按序号取 */
    private var mvBackups: Pair<List<String>, List<String>> = emptyList<String>() to emptyList()
    private var mvTryIndex = 0

    /** 视频流里每条已经试到第几个备份节点 / 重取过几次 */
    private val videoTryIndex = mutableMapOf<String, Int>()
    private val videoRefetchCount = mutableMapOf<String, Int>()

    private val videoPosMs = mutableMapOf<String, Long>()
    private var videoPage = 0

    private val videoPrefs = prefs

    private var lastVideoLoadAt = 0L

    /**
     * 点一支 MV：现解析 mp4（fnval=1 的 durl），交给同一个播放器，但这次是带画面的。
     * 视频页由 AppScaffold 根据 state.playingMv 盖上来。
     */
    fun openMv(mv: MvItem, resign: Boolean = false, startMs: Long = 0L, cid: Long? = null, page: Int = 1) {
        pausePlayer()
        write {
            it.copy(
                playingMv = mv,
                mvLoading = true,
                mvStartMs = startMs,
                mvPages = if (it.mvPagesFor == mv.id) it.mvPages else emptyList(),
                mvPage = page,
            )
        }
        val realCid = cid ?: mv.cid.takeIf { it > 0 }
        scope.launch {
            if (mv.sourceId == "bilibili" && read().mvPagesFor != mv.id) {
                val pages = runCatching { bili()?.pages(mv.id) }.getOrNull().orEmpty()
                if (pages.isNotEmpty()) {
                    write { it.copy(mvPages = pages, mvPagesFor = mv.id) }
                }
            }
            val stream = resolveMvStream(mv, resign, realCid)
            if (stream == null) {
                YLog.w("mv", "MV 没取到可播地址：${mv.title}")
                write {
                    it.copy(
                        mvLoading = false,
                        notice = Notice(NoticeKind.Network, "这支 MV 没取到可播地址"),
                    )
                }
                return@launch
            }
            val streams = run {
                val merged = read().videoStreams + (mv.id to stream)
                if (merged.size <= 60) merged else merged.entries.drop(merged.size - 60).associate { it.key to it.value }
            }
            write {
                it.copy(
                    mvLoading = false,
                    mvUrl = stream.videoUrl,
                    mvAudioUrl = stream.audioUrl,
                    mvQuality = stream.label,
                    mvVariants = stream.variants,
                    videoStreams = streams,
                    mvHeaders = stream.headers,
                )
            }
            mvnodesSet(stream.videoUrl, stream.videoBackups)
            // 记住的画质档：源给了多档、且用户上次选过，就自动切过去，不用每次手点（B14）
            autoPickRememberedQuality(stream)
            YLog.i("mv", "MV 开播：${mv.title} (${stream.label})")
            Bus.publish(
                Topic.VIDEO_STREAM,
                VideoStreamPayload(mv.id, "ready", hostLabel(stream.videoUrl), stream.label, ""),
                from = "vm",
            )
        }
    }

    /** 解析一条 MV 的可播地址：抖音走现签缓存，B 站走 dash；解析前先看有没有可复用的直链 */
    private suspend fun resolveMvStream(mv: MvItem, resign: Boolean = false, cid: Long? = null): com.yanchi.music.data.model.MvStream? {
        return io {
            if (mv.sourceId == "douyin") {
                if (!com.yanchi.music.core.source.SourceToggle.isEnabled("soda")) {
                    YLog.i("douyin", "抖音在内容源里关掉了，跳过现签")
                    return@io null
                }
                if (resign || douyinPlays[mv.id] == null) {
                    val raw = runCatching {
                        // 重签路径要新直链，不吃 90 秒缓存
                        com.yanchi.music.data.source.douyin.DouyinWeb.feedJson(20, force = true)
                    }.getOrNull()
                    if (raw != null) {
                        val r = com.yanchi.music.data.source.douyin.DouyinFeed.parse(raw)
                        r.playUrls.forEach { (k, v) -> douyinPlays[k] = v }
                        YLog.i("douyin", "重新现签 ${r.playUrls.size} 条直链")
                    } else {
                        YLog.w("douyin", "重新现签失败（WebView 没拿到 feed）")
                    }
                }
                val url = douyinPlays[mv.id] ?: mv.directUrl ?: return@io null
                return@io com.yanchi.music.data.model.MvStream(
                    videoUrl = url,
                    label = "抖音 H.264",
                    headers = mapOf(
                        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
                        "Referer" to "https://www.douyin.com/",
                    ),
                )
            }
            if (!resign && cid == null) {
                val hit = read().videoStreams[mv.id]
                if (hit != null) {
                    YLog.i("mv", "复用视频流直链: ${mv.title} (${hit.label})")
                    return@io hit
                }
            }
            val src = bili() ?: return@io null
            runCatching { src.mvStream(mv.id, cid) }
                .getOrElse {
                    YLog.w("mv", "MV 解析失败 ${mv.title}: ${it.message}")
                    null
                }
        }
    }

    /**
     * 视频流里当前屏准备直链：只看这一条，不阻塞列表。
     * 同一条已有直链 / 30 秒内失败过 / 并发超过 3 条，都不再发请求。
     */
    fun requestVideoStream(mv: MvItem) {
        val st = read()
        if (st.videoStreams.containsKey(mv.id)) return
        val failedAt = videoStreamFailedAt[mv.id]
        if (failedAt != null && System.currentTimeMillis() - failedAt < 30_000L) return
        if (videoStreamPending.size >= 3) return
        pausePlayer()
        if (!videoStreamPending.add(mv.id)) return
        scope.launch {
            try {
                val stream = resolveMvStream(mv)
                if (stream == null) {
                    markVideoStreamDead(mv)
                    return@launch
                }
                val merged = run {
                    val m = read().videoStreams + (mv.id to stream)
                    if (m.size <= 60) m else m.entries.drop(m.size - 60).associate { it.key to it.value }
                }
                write { it.copy(videoStreams = merged, videoStreamErrors = it.videoStreamErrors - mv.id) }
                YLog.i("video", "直链就绪：${mv.title} (${stream.label})")
            } catch (e: Exception) {
                YLog.w("video", "取流异常 ${mv.title}: ${e.message}")
                markVideoStreamDead(mv)
            } finally {
                videoStreamPending.remove(mv.id)
            }
        }
    }

    /** 自动连播：顺当前列表找下一条，没有就什么都不做 */
    fun nextMv(current: MvItem) {
        val st = read()
        val list = if (st.discoverVideo.isEmpty()) st.videoItems else st.discoverVideo
        val idx = list.indexOfFirst { it.id == current.id }
        val next = list.getOrNull(idx + 1)
        if (next == null) {
            YLog.i("mv", "自动连播：没有下一条了")
            return
        }
        openMv(next)
    }

    /** 打开社交面板数据：B 站拉弹幕 + 首屏评论；其他源如实说读不到 */
    fun loadVideoSocial(mv: MvItem, cid: Long) {
        write { it.copy(mvCid = cid, mvPlatform = mv.sourceId) }
        if (mv.sourceId == "douyin") {
            loadDouyinSocial(mv)
            return
        }
        if (mv.sourceId != "bilibili") {
            write {
                it.copy(
                    mvDanmaku = emptyList(),
                    mvDanmakuFor = mv.id,
                    mvComments = emptyList(),
                    commentsError = "这个源没有弹幕/评论接口",
                )
            }
            return
        }
        scope.launch {
            val src = bili()
            if (src == null) {
                write { it.copy(mvDanmaku = emptyList(), mvDanmakuFor = mv.id) }
                return@launch
            }
            val realCid = if (cid > 0) cid else mv.cid
            val cues = runCatching { src.danmaku(realCid, mv.durationMs) }.getOrNull().orEmpty()
            write { it.copy(mvCid = realCid, mvDanmaku = cues, mvDanmakuFor = "${mv.id}:$realCid") }
            if (mv.aid <= 0) {
                write { it.copy(commentsError = "这条没拿到 aid，评论读不到") }
                return@launch
            }
            write { it.copy(mvCommentsLoading = true, mvCommentsFor = mv.id) }
            val page = runCatching { src.commentsPage(mv.aid, 1, 20) }.getOrNull()
            if (page == null) {
                write { it.copy(mvCommentsLoading = false, commentsError = "评论接口没读到") }
                return@launch
            }
            val list = page.list
            write {
                it.copy(
                    mvComments = list,
                    mvCommentCount = if (page.total > 0) page.total else list.size,
                    mvCommentsLoading = false,
                    mvCommentsFor = mv.id,
                    commentsError = if (list.isEmpty()) "这条还没读到评论（可能已关闭评论区）" else null,
                    mvCommentsNext = page.next,
                    mvCommentsEnd = page.end && page.next <= 0L || list.isEmpty(),
                    mvCommentsMore = false,
                    mvReplies = emptyMap(),
                    mvCommentsAid = mv.aid,
                )
            }
        }
    }

    /**
     * 抖音那条的弹幕与评论。
     *
     * 两条走的路不一样，别混：
     *  弹幕 —— **免签**，`aweme/v1/web/danmaku/list` 只要 `danmaku_type=0` + `item_id`，
     *          裸 HTTP 就回 200（实测 6 页 1,206 条，跟详情里的 danmaku_cnt 对得上）；
     *  评论 —— 要 `a_bogus`，所以让隐藏 WebView 开这条视频页、把页面自己发的那条
     *          `comment/list` URL 截下来，再用原生 OkHttp 原样复放（`DouyinSocial`）。
     *          截不到就如实报错，不编评论。
     *
     * `mvCommentsAid = -1` 是哨兵：B 站用 aid 翻页，抖音用 aweme_id + cursor，靠它区分。
     */
    private fun loadDouyinSocial(mv: MvItem) {
        write {
            it.copy(
                mvDanmaku = emptyList(),
                mvDanmakuFor = "${mv.id}:dy",
                mvComments = emptyList(),
                mvCommentsLoading = true,
                mvCommentsFor = mv.id,
                mvCommentsEnd = true,
                mvCommentsNext = 0L,
                mvCommentsAid = -1L,
                commentsError = null,
            )
        }
        scope.launch {
            val cues = runCatching { com.yanchi.music.data.source.douyin.DouyinBarrage.list(mv.id) }
                .getOrNull().orEmpty()
            write { it.copy(mvDanmaku = cues, mvDanmakuFor = "${mv.id}:dy", mvCid = 0L) }
            YLog.i("douyin", "这条的弹幕 ${cues.size} 条（aweme=${mv.id}）")

            val page = runCatching { com.yanchi.music.data.source.douyin.DouyinSocial.comments(mv.id, 0L, 20) }
                .getOrNull()
            if (page == null) {
                write {
                    it.copy(
                        mvCommentsLoading = false,
                        commentsError = "抖音评论没读到：签名 URL 没截到（WebView 没跑起来或风控）",
                    )
                }
                return@launch
            }
            write {
                it.copy(
                    mvComments = page.list,
                    mvCommentCount = if (page.total > 0) page.total else page.list.size,
                    mvCommentsLoading = false,
                    mvCommentsFor = mv.id,
                    commentsError = if (page.list.isEmpty()) "这条还没读到评论（可能已关闭评论区）" else null,
                    mvCommentsNext = page.next,
                    mvCommentsEnd = page.end,
                    mvCommentsMore = false,
                    mvReplies = emptyMap(),
                )
            }
        }
    }

    fun openComments() {
        write { it.copy(commentsOpen = true) }
        // 打开面板顺手把平台表情包捞一遍：码表和图都落到本机，评论里的 [笑哭] 不再是死码
        scope.launch {
            com.yanchi.music.data.social.EmotePacks.ensure(ctx(), scope) {
                val r = com.yanchi.music.data.social.EmotePacks.rev
                write { s -> if (s.emoteRev == r) s else s.copy(emoteRev = r) }
            }
            // 抖音那份表也顺手捞（接口 214 个码、不要签名）：现在抖音评论还读不到，
            // 但表和图先落地，等评论接上就有图可贴，不用再等一次 7 天缓存
            runCatching { com.yanchi.music.data.social.DouyinEmotes.ensure(ctx(), scope) }
            val r = com.yanchi.music.data.social.EmotePacks.rev
            write { s -> if (s.emoteRev == r) s else s.copy(emoteRev = r) }
        }
    }
    fun closeComments() = write { it.copy(commentsOpen = false) }

    fun loadMoreComments() {
        val st = read()
        if (st.mvCommentsMore || st.mvCommentsEnd) return
        val douyin = st.mvCommentsAid < 0L
        if (!douyin && st.mvCommentsAid <= 0L) return
        write { it.copy(mvCommentsMore = true) }
        scope.launch {
            if (douyin) {
                val page = runCatching {
                    com.yanchi.music.data.source.douyin.DouyinSocial.comments(
                        st.mvCommentsFor, st.mvCommentsNext, 20,
                    )
                }.getOrNull()
                if (page == null) {
                    write { it.copy(mvCommentsMore = false, mvCommentsEnd = true) }
                    return@launch
                }
                write {
                    it.copy(
                        mvComments = it.mvComments + page.list,
                        mvCommentsNext = page.next,
                        mvCommentsEnd = page.end,
                        mvCommentsMore = false,
                    )
                }
                return@launch
            }
            val src = bili()
            val page = if (src == null) null else runCatching {
                if (st.mvCommentsNext > 0) src.commentsCursor(st.mvCommentsAid, st.mvCommentsNext, 20)
                else src.commentsPage(st.mvCommentsAid, 2, 20)
            }.getOrNull()
            if (page == null) {
                write { it.copy(mvCommentsMore = false) }
                return@launch
            }
            write {
                it.copy(
                    mvComments = it.mvComments + page.list,
                    mvCommentsNext = page.next,
                    mvCommentsEnd = page.end && page.next <= 0L || page.list.isEmpty(),
                    mvCommentsMore = false,
                )
            }
        }
    }

    /**
     * 展开一条评论下的回复。
     *
     * 以前这里只认 B 站：`aid <= 0` 直接 return —— 抖音用的是 `mvCommentsAid = -1` 哨兵，
     * 于是抖音评论区「展开 N 条回复」点了永远没反应（这不是慢，是函数一进门就返回了）。
     * 现在按平台分路：抖音走 `comment/list/reply` 现签复放，B 站走 `subReplies`。
     */
    fun loadReplies(c: com.yanchi.music.data.model.VideoComment) {
        val st = read()
        if (c.rootId.isBlank()) return
        if (st.mvRepliesLoading.contains(c.rootId)) return
        val douyin = st.mvCommentsAid < 0L
        val aid = st.mvCommentsAid
        if (!douyin && aid <= 0L) return
        if (douyin && st.mvCommentsFor.isBlank()) return
        write { it.copy(mvRepliesLoading = it.mvRepliesLoading + c.rootId) }
        scope.launch {
            val page = if (douyin) {
                runCatching {
                    com.yanchi.music.data.source.douyin.DouyinSocial.replies(
                        st.mvCommentsFor, c.rootId, 0L, 10,
                    )
                }.getOrNull()
            } else {
                val src = bili()
                if (src == null) null else runCatching { src.subReplies(aid, c.rootId, 1, 10) }.getOrNull()
            }
            if (page == null) {
                YLog.w("douyin", "回复没读到 comment=${c.rootId}（抖音=${douyin}）")
                write { it.copy(mvRepliesLoading = it.mvRepliesLoading - c.rootId) }
                return@launch
            }
            if (page.list.isEmpty()) YLog.w("douyin", "回复 0 条 comment=${c.rootId}")
            write {
                it.copy(
                    mvReplies = it.mvReplies + (c.rootId to page.list),
                    mvRepliesLoading = it.mvRepliesLoading - c.rootId,
                )
            }
        }
    }

    fun collapseReplies(c: com.yanchi.music.data.model.VideoComment) = write {
        it.copy(mvReplies = it.mvReplies - c.rootId, mvRepliesLoading = it.mvRepliesLoading - c.rootId)
    }


    /**
     * 视频流哪条播不动了：先顺备份节点换，备份试完再重取直链（最多两次），都不行才判死。
     */
    fun failoverVideoStream(mv: MvItem): Boolean {
        val cur = read().videoStreams[mv.id] ?: return false
        val idx = videoTryIndex[mv.id] ?: 0
        val vNext = cur.videoBackups.getOrNull(idx)
        if (vNext == null) {
            val refetched = videoRefetchCount[mv.id] ?: 0
            if (refetched >= 2) {
                YLog.w("video", "备份节点都试完、重取 2 次仍不通 -> ${mv.id}")
                markVideoStreamDead(mv)
                return false
            }
            videoRefetchCount[mv.id] = refetched + 1
            YLog.w("video", "备份节点都试完，重取直链(${refetched + 1}/2) -> ${mv.id}")
            videoTryIndex[mv.id] = 0
            videoStreamFailedAt.remove(mv.id)
            write { it.copy(videoStreams = it.videoStreams - mv.id) }
            requestVideoStream(mv)
            return true
        }
        videoTryIndex[mv.id] = idx + 1
        YLog.w("video", "起不来，切节点(${idx + 1}/${cur.videoBackups.size}) -> ${hostLabel(vNext)}")
        write { it.copy(videoStreams = it.videoStreams + (mv.id to cur.copy(videoUrl = vNext))) }
        return true
    }

    private fun mvnodesSet(current: String, backups: List<String>) {
        val nodes = listOf(current) + backups
        write { it.copy(mvNodes = nodes) }
    }

    fun pickMvNode(url: String) {
        val cur = read()
        val idx = mvBackups.first.indexOf(url)
        mvTryIndex = if (idx >= 0) idx + 1 else 0
        val audio = if (idx >= 0) mvBackups.second.getOrNull(idx) ?: cur.mvAudioUrl else cur.mvAudioUrl
        YLog.i("mv", "手动切节点 -> ${hostLabel(url)}")
        write {
            it.copy(
                mvUrl = url,
                mvAudioUrl = audio,
                mvNodes = listOf(url) + mvBackups.first.filter { it != url },
            )
        }
    }

    fun failoverMvPlayback(): Boolean {
        val cur = read()
        val vNext = mvBackups.first.getOrNull(mvTryIndex)
        if (vNext == null) {
            YLog.w("mv", "备份节点都试完了，交给上层报错")
            return false
        }
        val aNext = mvBackups.second.getOrNull(mvTryIndex) ?: cur.mvAudioUrl
        mvTryIndex++
        YLog.w("mv", "起不来，切节点($mvTryIndex/${mvBackups.first.size}) -> ${hostLabel(vNext)}")
        write { it.copy(mvUrl = vNext, mvAudioUrl = aNext) }
        return true
    }

    fun markVideoStreamDead(mv: MvItem) {
        videoStreamPending.remove(mv.id)
        videoStreamFailedAt[mv.id] = System.currentTimeMillis()
        write {
            it.copy(
                videoStreams = it.videoStreams - mv.id,
                videoStreamErrors = it.videoStreamErrors + (mv.id to Notice(NoticeKind.Network, "直链播不动")),
            )
        }
        Bus.publish(
            Topic.VIDEO_STREAM,
            VideoStreamPayload(mv.id, "dead", "", "", "直链播不动"),
            from = "vm",
        )
    }

    fun retryVideoStream(mv: MvItem) {
        videoStreamFailedAt.remove(mv.id)
        videoTryIndex[mv.id] = 0
        write {
            it.copy(videoStreams = it.videoStreams - mv.id, videoStreamErrors = it.videoStreamErrors - mv.id)
        }
        requestVideoStream(mv)
    }

    /** 取流完自动挑「上次记住的那一档」；拿不到同名档就保持默认最高档 */
    private fun autoPickRememberedQuality(stream: com.yanchi.music.data.model.MvStream) {
        if (!com.yanchi.music.data.local.VideoPlayPrefs.rememberQuality()) return
        val want = com.yanchi.music.data.local.VideoPlayPrefs.qualityLabel() ?: return
        if (want == stream.label) return
        val hit = stream.variants.firstOrNull { it.label == want } ?: run {
            YLog.i("mv", "记住的档位 $want 这条没有，保持 ${stream.label}")
            return
        }
        YLog.i("mv", "记住的画质档 $want -> 自动切（默认 ${stream.label}）")
        switchMvQuality(hit)
    }

    fun switchMvQuality(v: com.yanchi.music.data.model.MvVariant) {
        val cur = read()
        val oldUrl = cur.mvUrl
        if (!oldUrl.isNullOrBlank()) mvLastGood = Triple(cur.mvQuality, oldUrl, cur.mvAudioUrl)
        mvBackups = emptyList<String>() to emptyList()
        mvTryIndex = 0
        write {
            it.copy(mvUrl = v.videoUrl, mvAudioUrl = v.audioUrl, mvQuality = v.label, mvNodes = emptyList())
        }
        YLog.i("mv", "切画质 -> ${v.label}")
    }

    fun revertMvQuality() {
        val good = mvLastGood ?: return
        mvLastGood = null
        write {
            it.copy(
                notice = Notice(NoticeKind.Info, "这档播不了，已退回 ${good.first}"),
                mvUrl = good.second,
                mvAudioUrl = good.third,
                mvQuality = good.first,
            )
        }
        YLog.w("mv", "画质回退 -> ${good.first}")
    }


    fun videoPosOf(id: String): Long = videoPosMs[id] ?: videoPrefs.getLong(id, 0L)

    fun saveVideoPos(id: String, ms: Long) {
        if (ms <= 0) return
        val old = videoPosMs[id] ?: 0L
        videoPosMs[id] = ms
        if (kotlin.math.abs(ms - old) > 2_000L) {
            videoPrefs.edit().putLong(id, ms).apply()
        }
    }

    fun videoPageIndex(): Int = videoPage

    fun saveVideoPageIndex(i: Int) {
        videoPage = i.coerceAtLeast(0)
        videoPrefs.edit().putInt("__page", videoPage).apply()
    }

    /** 视频流首屏：B 站热门流，抖音开着就再并一路；5 分钟内已有列表就直接复用，不打断在看的那条 */
    fun loadVideo(refresh: Boolean = false) {
        val st = read()
        if (!refresh && st.discoverVideo.isNotEmpty() && System.currentTimeMillis() - lastVideoLoadAt < 300_000L) {
            YLog.i("discover", "视频流 5 分钟内加载过，复用现有列表（不打断正在看的那条）")
            return
        }
        lastVideoLoadAt = System.currentTimeMillis()
        write { it.copy(discoverLoading = !refresh, discoverRefreshing = refresh) }
        scope.launch {
            val bili = bili()
            val biliOn = bili != null
            val douyinOn = com.yanchi.music.core.source.SourceToggle.isEnabled("soda")
            val list = if (bili == null) emptyList() else runCatching { bili.videoFeed(0, 20) }.getOrDefault(emptyList())
            write {
                it.copy(
                    discoverVideo = if (biliOn || !douyinOn) list else it.discoverVideo,
                    discoverLoading = false,
                    discoverRefreshing = false,
                    discoverHasMore = true,
                )
            }
            YLog.i("discover", "视频流首屏 B站 ${list.size} 条")
            Bus.publish(Topic.VIDEO_FEED, VideoFeedPayload(list.size, list.size, 0), from = "vm")
            if (!douyinOn) {
                if (!biliOn) write { it.copy(discoverLoading = false, discoverRefreshing = false) }
                return@launch
            }
            val raw = runCatching { com.yanchi.music.data.source.douyin.DouyinWeb.feedJson(20) }.getOrNull()
            if (raw == null) {
                write { it.copy(discoverLoading = false, discoverRefreshing = false) }
                return@launch
            }
            val dy = com.yanchi.music.data.source.douyin.DouyinFeed.parse(raw)
            dy.playUrls.forEach { (k, v) -> douyinPlays[k] = v }
            val merged = dedupVideo(read().discoverVideo + dy.items)
            write {
                it.copy(discoverVideo = merged, discoverVideoPage = 0, discoverLoading = false, discoverRefreshing = false)
            }
            YLog.i("discover", "视频流首屏合计 ${merged.size} 条（含抖音 ${dy.items.size} 条）")
        }
    }

    /** 视频流翻页：B 站下一页 + 抖音再来一批，去重后追加 */
    fun loadMoreVideo() {
        val st = read()
        if (st.discoverLoading || st.discoverRefreshing || !st.discoverHasMore) return
        write { it.copy(discoverLoading = true) }
        scope.launch {
            val page = st.discoverVideoPage + 1
            val bili = bili()
            val next = if (bili == null) emptyList() else runCatching { bili.videoFeed(page, 20) }.getOrDefault(emptyList())
            val douyinOn = com.yanchi.music.core.source.SourceToggle.isEnabled("soda")
            val dyItems = if (douyinOn) {
                // fresh = true：签名可以复用，内容不行。不带它拿回来的是 30 分钟前同一批 12 条，
                // 去重后一条都进不来，界面上就是「滚到底也不加载下一页」。
                val raw = runCatching {
                    com.yanchi.music.data.source.douyin.DouyinWeb.feedJson(20, fresh = true)
                }.getOrNull()
                if (raw == null) {
                    emptyList()
                } else {
                    val dy = com.yanchi.music.data.source.douyin.DouyinFeed.parse(raw)
                    dy.playUrls.forEach { (k, v) -> douyinPlays[k] = v }
                    dy.items
                }
            } else emptyList()
            val added = dedupVideo(next + dyItems).filter { item -> read().discoverVideo.none { it.id == item.id } }
            val total = read().discoverVideo.size + added.size
            write {
                it.copy(
                    discoverVideo = it.discoverVideo + added,
                    discoverVideoPage = page,
                    discoverLoading = false,
                    // 只要还有任意一个源能出，就算还有下一页。
                    // 原来只判 B 站那一页 —— B 站关着时 next 恒空，hasMore 立刻变 false，
                    // 抖音还能出也永远不再翻了（用户反馈的"滚到底不加载"就是这个）。
                    discoverHasMore = next.isNotEmpty() || dyItems.isNotEmpty(),
                )
            }
            YLog.i("discover", "视频流第 $page 页 +${added.size}，共 $total 条")
            Bus.publish(Topic.VIDEO_FEED, VideoFeedPayload(total, added.size, page), from = "vm")
        }
    }

    internal fun dedupVideo(list: List<MvItem>): List<MvItem> {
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
        write { it.copy(playingMv = null, mvLoading = false, mvUrl = null, mvAudioUrl = null, mvQuality = "") }
    }
}

/** 取 URL 的主机名，日志里只写域名，避免把签名直链整条打出来 */
private fun hostLabel(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: "-"
