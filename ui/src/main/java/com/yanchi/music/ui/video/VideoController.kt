package com.yanchi.music.ui.video

import com.yanchi.music.core.bus.Bus
import com.yanchi.music.core.bus.Topic
import com.yanchi.music.core.bus.VideoFeedPayload
import com.yanchi.music.core.coroutines.io
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.source.VideoSource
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
    private val videoOf: (String) -> VideoSource?,
    private val prefs: android.content.SharedPreferences,
    private val ctx: () -> android.content.Context,
) {

    /** 视频流列表里当前屏的直链缓存（id -> 直链），滑回来不用重解析 */
    private val videoStreamPending = java.util.Collections.synchronizedSet(HashSet<String>())
    /** 每条取流是什么时候开始要的：用来揪出卡死不放的 pending（见 [pruneStalePending]） */
    private val videoStreamSince = java.util.Collections.synchronizedMap(HashMap<String, Long>())
    /** 这条用户点了几次重试：界面文案要据此说「重试 N 次仍取不到」，不能点了跟没点一样 */
    private val videoRetryCount = java.util.Collections.synchronizedMap(HashMap<String, Int>())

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
            // 分 P 是 B 站独有的能力，别的源 parts() 返回空，所以不再先判 sourceId
            if (read().mvPagesFor != mv.id) {
                val pages = runCatching { videoOf(mv.sourceId)?.parts(mv.id) }.getOrNull().orEmpty()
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
        }
    }

    /**
     * 解析一条 MV 的可播地址。
     *
     * 以前这里一半的代码是在替抖音办事：判断 `sourceId == "douyin"`、调 `DouyinWeb.feedJson`、
     * 维护 `douyinPlays`、拼抖音的 UA/Referer。现在全在 `DouyinSource.stream` 里，
     * 这里只问「这条视频的源能不能给我一个直链」。
     */
    private suspend fun resolveMvStream(mv: MvItem, resign: Boolean = false, cid: Long? = null): com.yanchi.music.data.model.MvStream? {
        return io {
            if (!resign && cid == null) {
                val hit = read().videoStreams[mv.id]
                if (hit != null) {
                    YLog.i("mv", "复用视频流直链: ${mv.title} (${hit.label})")
                    return@io hit
                }
            }
            val src = videoOf(mv.sourceId) ?: run {
                // 这里以前静默返回 null：卡片 sourceId 与注册 id 对不上时，界面只说「直链播不动」，
                // 日志里查不到任何线索（0.24.5 抖音播不了就是这么被藏住的）。
                YLog.w("mv", "没有源认领这条：sourceId=${mv.sourceId}，注册 id 可能对不上 —— ${mv.title}")
                return@io null
            }
            runCatching { src.stream(mv.id, cid, resign) }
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
        // 下面每个 return 以前都是静默的：用户在真机上点「点这里重试」，
        // 日志里一个字都不留，根本没法判断是没点上、被挡了、还是又失败了（0.24.4 真机）。
        if (st.videoStreams.containsKey(mv.id)) {
            YLog.i("video", "取流跳过：这条已经有流了 ${mv.title}")
            return
        }
        val failedAt = videoStreamFailedAt[mv.id]
        if (failedAt != null && System.currentTimeMillis() - failedAt < 30_000L) {
            val left = (30_000L - (System.currentTimeMillis() - failedAt)) / 1000L
            YLog.i("video", "取流跳过：冷却中（还剩 ${left}s）${mv.title}")
            return
        }
        pruneStalePending()
        if (videoStreamPending.size >= 3) {
            YLog.w("video", "取流跳过：同时在飞已满 3 条 ${videoStreamPending}，${mv.title} 这轮不要了")
            write { it.copy(notice = Notice(NoticeKind.Info, "同时在取 3 条，等一条回来再点")) }
            return
        }
        pausePlayer()
        if (!videoStreamPending.add(mv.id)) {
            YLog.i("video", "取流跳过：这条正在取流中 ${mv.title}")
            return
        }
        videoStreamSince[mv.id] = System.currentTimeMillis()
        scope.launch {
            try {
                val stream = resolveMvStream(mv)
                if (stream == null) {
                    // 分因：源压根不存在（卡片记的 id 与注册 id 对不上）和源给了个 null
                    // 是两回事。以前一律「直链播不动」，看着像网络问题，其实是查表失败（0.24.6 真机 40 次）。
                    val known = videoOf(mv.sourceId)
                    markVideoStreamDead(
                        mv,
                        if (known == null) "卡片记的源「${mv.sourceId}」现在没有对应源" else null,
                    )
                    return@launch
                }
                val merged = run {
                    val m = read().videoStreams + (mv.id to stream)
                    if (m.size <= 60) m else m.entries.drop(m.size - 60).associate { it.key to it.value }
                }
                videoRetryCount.remove(mv.id)
                write { it.copy(videoStreams = merged, videoStreamErrors = it.videoStreamErrors - mv.id) }
                YLog.i("video", "直链就绪：${mv.title} (${stream.label})")
            } catch (e: Exception) {
                YLog.w("video", "取流异常 ${mv.title}: ${e.message}")
                markVideoStreamDead(mv)
            } finally {
                videoStreamPending.remove(mv.id)
                videoStreamSince.remove(mv.id)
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
    /**
     * 当前这条视频的弹幕与评论。
     *
     * 以前这个方法按 `sourceId` 三分支（douyin 一套、bilibili 一套、其余报错），
     * 弹幕和评论各写两遍。现在只做一件事：问这条视频的源「你给不给」，给不了就报它自己的文案。
     *
     * 两条链路的差异仍在源里（B 站读评论要 aid、抖音要现签复放 `comment/list`），
     * 但控制器不再需要知道这些。
     */
    fun loadVideoSocial(mv: MvItem, cid: Long) {
        // 同一条：弹幕/评论已经装过就别再拉一次（上下滑回来、面板开关都会走到这里）。
        // 现签一条要 5 秒以上，重复拉等于把常驻页一直占着，下一次真该拉的时候反而超时。
        val same = read().mvCommentsFor == mv.id
        write {
            it.copy(
                mvCid = if (cid > 0) cid else mv.cid,
                mvPlatform = mv.sourceId,
                mvCommentsFor = mv.id,
                // 换条：先把上一条的评论清空。以前不清，切条后列表里还是上一条的内容，
                // 标题也还是上一条的「评论 202」——用户看到的就是「切了视频评论没刷新」。
                mvComments = if (same) it.mvComments else emptyList(),
                mvCommentCount = if (same) it.mvCommentCount else 0,
                mvCommentsNext = 0L,
                mvCommentsEnd = true,
                mvCommentsMore = false,
                mvReplies = emptyMap(),
                mvRepliesLoading = emptySet(),
                mvCommentsAid = 0L,
                commentsError = null,
            )
        }
        val src = videoOf(mv.sourceId)
        if (src == null) {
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
            val realCid = if (cid > 0) cid else mv.cid
            val danmakuKey = "${mv.id}:$realCid"
            if (!same || read().mvDanmakuFor != danmakuKey) {
                val cues = runCatching { src.danmaku(mv.id, realCid, mv.durationMs) }.getOrNull().orEmpty()
                write { it.copy(mvCid = realCid, mvDanmaku = cues, mvDanmakuFor = danmakuKey) }
                YLog.i("mv", "这条的弹幕 ${cues.size} 条（${src.id} ${mv.id}）")
            }
            // 要开页面现签的源（抖音）不在这里拉评论：一条 5–15 秒还独占常驻页，
            // 切一条拉一次会把签名页打爆（0.24.9 前的日志：6 次现签 5 次超时）。
            // 这类源等用户真的打开评论面板时再拉一次。
            if (src.commentsNeedPage) {
                if (!same) YLog.i("mv", "这条的评论要现签，等打开面板再拉（${src.id} ${mv.id}）")
                return@launch
            }
            if (same) {
                // 这一条的评论试过了就不再自动拉：成功有列表、失败有文案，两种都别在用户
                // 上下滑回来时再花一次请求。
                val st = read()
                if (st.mvComments.isNotEmpty() || st.commentsError != null) {
                    YLog.i("mv", "这条的评论已经装过（${st.mvComments.size} 条），不再重拉")
                    return@launch
                }
            }
            fetchComments(mv.id, mv.aid, src)
        }
    }

    /**
     * 拉这一条的第一页评论（调用方保证 mv.id == mvCommentsFor，且当前没有列表也还没报错）。
     *
     * 从 [loadVideoSocial] 里抽出来，是因为「开页面现签」的源要等用户打开面板才值得花这一次
     * 5–15 秒 —— 两条链要共用同一段读写状态的代码。
     */
    private suspend fun fetchComments(
        videoId: String,
        aid: Long,
        src: com.yanchi.music.data.source.VideoSource,
    ) {
        write { it.copy(mvCommentsLoading = true, mvCommentsFor = videoId) }
        val page = runCatching { src.comments(videoId, aid, 0L, 20) }.getOrNull()
        if (page == null) {
            write { it.copy(mvCommentsLoading = false, commentsError = src.commentFailText) }
            return
        }
        val list = page.list
        write {
            it.copy(
                mvComments = list,
                mvCommentCount = if (page.total > 0) page.total else list.size,
                mvCommentsLoading = false,
                mvCommentsFor = videoId,
                commentsError = if (list.isEmpty()) "这条还没读到评论（可能已关闭评论区）" else null,
                mvCommentsNext = page.next,
                mvCommentsEnd = page.end && page.next <= 0L || list.isEmpty(),
                mvCommentsMore = false,
                mvReplies = emptyMap(),
                mvCommentsAid = aid,
            )
        }
    }

    /**
     * 评论读失败后手动重试。
     *
     * 现签源（抖音）失败大多是签名页被别的链路占着、或者页面还没 ready，
     * 隔几秒重来一次通常就能出 —— 以前只能关面板再打开，那等于又排一次队。
     * 重试只清错误、保留「这条是谁」，拉到什么都由 [fetchComments] 写回。
     */
    fun retryComments() {
        val st = read()
        val videoId = st.mvCommentsFor
        if (videoId.isBlank() || st.mvCommentsLoading) return
        val src = videoOf(st.mvPlatform) ?: return
        write {
            it.copy(
                commentsError = null,
                mvComments = emptyList(),
                mvReplies = emptyMap(),
                mvCommentsNext = 0L,
                mvCommentsEnd = true,
            )
        }
        YLog.i("comments", "手动重试评论（${src.id} $videoId）")
        scope.launch { fetchComments(videoId, st.mvCommentsAid, src) }
    }

    fun openComments() {
        write { it.copy(commentsOpen = true) }
        refreshCommentAbility()
        // 要开页面现签的源，评论到这一步才拉：面板已经开着，界面显示的就是这条的 loading。
        val st = read()
        // 具体是哪一条由 mvCommentsFor 说了算：它由 loadVideoSocial 在切条时写好。
        // 「这条还没装过」= 列表空、没有错误文案、也没在拉 —— 这时才值得花一次现签。
        val awemeId = st.mvCommentsFor
        if (awemeId.isNotBlank() && st.mvComments.isEmpty() &&
            st.commentsError == null && !st.mvCommentsLoading
        ) {
            val src = videoOf(st.mvPlatform)
            if (src != null && src.commentsNeedPage) {
                YLog.i("comments", "面板打开，开始现签拉这条的评论（$awemeId）")
                scope.launch { fetchComments(awemeId, st.mvCommentsAid, src) }
            }
        }
        // 打开面板顺手把平台表情包捞一遍：码表和图都落到本机，评论里的 [笑哭] 不再是死码
        scope.launch {
            // 把注册表里所有站的表情包各备一份（B 站要登录态、抖音 214 个码不要签名），
            // 哪个站失败只记日志，不影响其它站，也不影响视频本身能播
            com.yanchi.music.data.source.SourceRegistry.warmEmotes(ctx(), scope)
            val r = com.yanchi.music.data.source.SourceRegistry.emoteRev()
            write { s -> if (s.emoteRev == r) s else s.copy(emoteRev = r) }
        }
    }
    fun closeComments() = write { it.copy(commentsOpen = false) }

    fun loadMoreComments() {
        val st = read()
        if (st.mvCommentsMore || st.mvCommentsEnd) return
        val src = videoOf(st.mvPlatform) ?: return
        if (st.mvCommentsFor.isBlank()) return
        write { it.copy(mvCommentsMore = true) }
        scope.launch {
            // cursor 传下去就够了：B 站内部有游标走 `commentsCursor`、没游标走页码版第 1 页；
            // 抖音忽略 aid，只认 aweme_id + cursor。以前这段判断在两个调用点各写一遍。
            val page = runCatching {
                src.comments(st.mvCommentsFor, st.mvCommentsAid, st.mvCommentsNext, 20)
            }.getOrNull()
            if (page == null) {
                write { it.copy(mvCommentsMore = false) }
                return@launch
            }
            write {
                it.copy(
                    mvComments = it.mvComments + page.list,
                    mvCommentsNext = page.next,
                    mvCommentsEnd = page.end || page.list.isEmpty(),
                    mvCommentsMore = false,
                )
            }
        }
    }

    /**
     * 展开一条评论下的回复。
     *
     * 以前按平台分两路（B 站 `subReplies(aid, …)`、抖音现签 `comment/list/reply`），
     * 而且判断靠 `mvCommentsAid = -1` 这个哨兵；哨兵一丢（比如哪次没写进去），
     * 抖音的「展开 N 条回复」就点了没反应。现在只问源。
     */
    fun loadReplies(c: com.yanchi.music.data.model.VideoComment) {
        val st = read()
        if (c.rootId.isBlank()) return
        if (st.mvRepliesLoading.contains(c.rootId)) return
        val src = videoOf(st.mvPlatform) ?: return
        if (st.mvCommentsFor.isBlank()) return
        write { it.copy(mvRepliesLoading = it.mvRepliesLoading + c.rootId) }
        scope.launch {
            val page = runCatching {
                src.replies(st.mvCommentsFor, st.mvCommentsAid, c.rootId, 0L, 10)
            }.getOrNull()
            if (page == null) {
                YLog.w("mv", "回复没读到 comment=${c.rootId}（${src.id}）")
                write { it.copy(mvRepliesLoading = it.mvRepliesLoading - c.rootId) }
                return@launch
            }
            if (page.list.isEmpty()) YLog.w("mv", "回复 0 条 comment=${c.rootId}")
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

    // ================= 评论写操作（点赞 / 发评论 / 回复）=================
    // 界面只说「点了这条的心」「发这句话」，不按平台分派；能力由源的 canWriteComments 决定。

    /** 打开评论面板时把「这个源能不能写」写进状态：不能写的源输入框就灰着，发了才失败更难看 */
    private fun refreshCommentAbility() {
        val src = videoOf(read().mvPlatform)
        write {
            it.copy(
                commentsCanWrite = src?.canWriteComments == true,
                commentsCanPostImages = src?.canPostImages == true,
                commentsNeedPage = src?.commentsNeedPage == true,
            )
        }
    }

    /**
     * 点赞 / 取消点赞。**先乐观改本地**（心立刻实心、数字 +1），接口失败了再回滚并说明原因
     * —— 点个赞等一次网络往返才有反馈，手感很差。
     */
    fun likeComment(c: com.yanchi.music.data.model.VideoComment) {
        val st = read()
        val src = videoOf(st.mvPlatform) ?: return
        if (!src.canWriteComments) {
            write { it.copy(notice = Notice(NoticeKind.Info, "这个源不支持点赞")) }
            return
        }
        val liked = st.mvCommentLiked.contains(c.id)
        val delta = if (liked) -1 else 1
        write {
            it.copy(
                mvComments = it.mvComments.map { x -> if (x.id == c.id) x.copy(likes = (x.likes + delta).coerceAtLeast(0)) else x },
                mvReplies = it.mvReplies.mapValues { (_, list) ->
                    list.map { x -> if (x.id == c.id) x.copy(likes = (x.likes + delta).coerceAtLeast(0)) else x }
                },
                mvCommentLiked = if (liked) it.mvCommentLiked - c.id else it.mvCommentLiked + c.id,
            )
        }
        scope.launch {
            val r = runCatching { src.likeComment(st.mvCommentsFor, st.mvCommentsAid, c.id, !liked) }
                .getOrElse { com.yanchi.music.data.model.CommentWrite.Fail("点赞请求出错：${it.message.orEmpty()}") }
            when (r) {
                is com.yanchi.music.data.model.CommentWrite.Ok -> Unit
                else -> {
                    val why = (r as? com.yanchi.music.data.model.CommentWrite.NeedLogin)?.message
                        ?: (r as? com.yanchi.music.data.model.CommentWrite.Fail)?.message
                        ?: "点赞失败"
                    // 回滚
                    write {
                        it.copy(
                            mvComments = it.mvComments.map { x ->
                                if (x.id == c.id) x.copy(likes = (x.likes - delta).coerceAtLeast(0)) else x
                            },
                            mvReplies = it.mvReplies.mapValues { (_, list) ->
                                list.map { x -> if (x.id == c.id) x.copy(likes = (x.likes - delta).coerceAtLeast(0)) else x }
                            },
                            mvCommentLiked = if (liked) it.mvCommentLiked + c.id else it.mvCommentLiked - c.id,
                            notice = Notice(NoticeKind.Info, why),
                        )
                    }
                }
            }
        }
    }

    /** 点某条评论的「回复」：输入框切到回复态，显示「回复 @某某」；再点一次取消 */
    fun setReplyTarget(c: com.yanchi.music.data.model.VideoComment) = write {
        val same = it.mvReplyParent == c.id && it.mvReplyRoot.isNotBlank()
        if (same) {
            it.copy(mvReplyRoot = "", mvReplyToName = "", mvReplyParent = "")
        } else {
            it.copy(
                // 根评论的 root 就是自己；子回复的 root 是它所属的楼（rootId）
                mvReplyRoot = c.rootId.ifBlank { c.id },
                mvReplyToName = c.user,
                mvReplyParent = c.id,
            )
        }
    }

    fun clearReplyTarget() = write { it.copy(mvReplyRoot = "", mvReplyToName = "", mvReplyParent = "") }

    /**
     * 发评论 / 发回复。
     *
     * 成功时把接口原样回来的那条插进列表（不是本地拼的假条目）：
     * - 新评论 → 插到第一页头部，总数 +1
     * - 回复 → 插到该楼已展开的回复尾部；楼没展开就只把它的 replyCount +1（点开时自然拉到）
     * 失败不改列表，只把原因说清（未登录 / csrf 过期 / 风控各是各的话）。
     */
    fun submitComment(
        text: String,
        images: List<com.yanchi.music.data.model.CommentImage> = emptyList(),
    ) {
        val body = text.trim()
        if (body.isEmpty() && images.isEmpty()) return
        val st = read()
        if (st.mvCommentsSending) return
        val src = videoOf(st.mvPlatform) ?: return
        if (!src.canWriteComments) {
            write { it.copy(notice = Notice(NoticeKind.Info, "这个源不支持发评论")) }
            return
        }
        if (images.isNotEmpty() && !src.canPostImages) {
            write { it.copy(notice = Notice(NoticeKind.Info, "这个源发评论带不了图")) }
            return
        }
        write { it.copy(mvCommentsSending = true) }
        scope.launch {
            val rootId = st.mvReplyRoot.takeIf { it.isNotBlank() }
            val parentId = st.mvReplyParent.takeIf { it.isNotBlank() }
            val r = runCatching {
                src.postComment(st.mvCommentsFor, st.mvCommentsAid, body, rootId, parentId, images)
            }.getOrElse { com.yanchi.music.data.model.CommentWrite.Fail("发评论出错：${it.message.orEmpty()}") }
            when (r) {
                is com.yanchi.music.data.model.CommentWrite.Ok -> {
                    val made = r.comment
                    write { s ->
                        if (rootId == null) {
                            s.copy(
                                mvComments = listOfNotNull(made) + s.mvComments.filter { it.id != made?.id },
                                mvCommentCount = s.mvCommentCount + 1,
                                mvCommentsSending = false,
                                mvReplyRoot = "", mvReplyToName = "", mvReplyParent = "",
                                notice = Notice(NoticeKind.Info, "评论发出去了"),
                            )
                        } else {
                            val opened = s.mvReplies.containsKey(rootId)
                            s.copy(
                                mvReplies = if (opened && made != null) {
                                    s.mvReplies + (rootId to (s.mvReplies[rootId].orEmpty() + made))
                                } else s.mvReplies,
                                mvComments = s.mvComments.map { c ->
                                    if (c.id == rootId) c.copy(replyCount = c.replyCount + 1) else c
                                },
                                mvCommentsSending = false,
                                mvReplyRoot = "", mvReplyToName = "", mvReplyParent = "",
                                notice = Notice(NoticeKind.Info, "回复发出去了"),
                            )
                        }
                    }
                }
                is com.yanchi.music.data.model.CommentWrite.NeedLogin -> write {
                    it.copy(mvCommentsSending = false, notice = Notice(NoticeKind.Info, r.message))
                }
                is com.yanchi.music.data.model.CommentWrite.Fail -> write {
                    it.copy(mvCommentsSending = false, notice = Notice(NoticeKind.Info, r.message))
                }
            }
        }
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

    /**
     * 卡片记的源 id 有没有对应的源。
     *
     * 这类错误以前只在用户点重试后才慢慢显形（0.24.5 抖音：卡片写 `douyin`、注册 id 是 `soda`，
     * 每条都取不到直链，界面上却写着「网络/风控」）。现在一铺完首屏就对着注册表核一遍，
     * 有对不上的当场报出来，不必等用户一条条点。
     */
    private fun warnUnknownSources(items: List<MvItem>, where: String) {
        if (items.isEmpty()) return
        val unknown = items.map { it.sourceId }.distinct().filter { videoOf(it) == null }
        if (unknown.isEmpty()) return
        YLog.w(
            "discover",
            "$where：有 ${items.count { it.sourceId in unknown }} 条卡片记的源 id 不在注册表 $unknown" +
                " —— 这些条目一定取不到直链（卡片 id 与注册 id 脱钩）",
        )
    }

    fun markVideoStreamDead(mv: MvItem, reason: String? = null) {
        videoStreamPending.remove(mv.id)
        videoStreamSince.remove(mv.id)
        videoStreamFailedAt[mv.id] = System.currentTimeMillis()
        val tries = videoRetryCount[mv.id] ?: 0
        // 一次没取到说「播不动」，点了重试还是不行就得换句话——
        // 原样再写一遍，用户看到的就是「点了没反应」。
        // [reason] 是调用方已经查明的原因（例如卡片源 id 对不上）：这种就别再写成「网络/风控」，
        // 不然用户按提示去查网络，永远查不到。
        val text = reason ?: if (tries <= 0) "直链播不动" else "重试 $tries 次仍取不到直链"
        // 界面会把 kind 拼成「（网络/风控）」后缀（NoticeKind.label()）。原因是查表/源侧时
        // 不能挂 Network——用户会照着「风控」去换网、开关飞行模式，永远修不好。
        val kind = if (reason != null) NoticeKind.Info else NoticeKind.Network
        YLog.w("video", "取流失败 ${mv.title}：$text（累计重试 $tries 次）")
        write {
            it.copy(
                videoStreams = it.videoStreams - mv.id,
                videoStreamErrors = it.videoStreamErrors + (mv.id to Notice(kind, text)),
            )
        }
    }

    fun retryVideoStream(mv: MvItem) {
        val n = (videoRetryCount[mv.id] ?: 0) + 1
        videoRetryCount[mv.id] = n
        YLog.i("video", "用户点重试，第 $n 次取流：${mv.title}")
        videoStreamFailedAt.remove(mv.id)
        // 上一次可能卡在 pending 里没退（现签页慢的时候会这样），先摘掉，别让重试被自己挡住
        videoStreamPending.remove(mv.id)
        videoStreamSince.remove(mv.id)
        videoTryIndex[mv.id] = 0
        write {
            it.copy(videoStreams = it.videoStreams - mv.id, videoStreamErrors = it.videoStreamErrors - mv.id)
        }
        requestVideoStream(mv)
    }

    /** 取流卡死超过 60 秒就视为泄漏，摘掉；否则三条一卡，之后所有条目都静默取不到流 */
    private fun pruneStalePending() {
        val now = System.currentTimeMillis()
        val stale = videoStreamSince.entries.filter { now - it.value > 60_000L }.map { it.key }
        if (stale.isEmpty()) return
        YLog.w("video", "取流卡死超过 60s，摘掉 $stale")
        stale.forEach { videoStreamPending.remove(it); videoStreamSince.remove(it) }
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
    /**
     * 视频流首屏。
     *
     * 以前写死「B 站一页 + 抖音一页」，两个名字各调各的接口，`douyinPlays` 还得在这儿补。
     * 现在问 `SourceRegistry.videos()` 要开着的视频源，谁申报了 [VideoSource.feedIsSlow] 谁后补：
     * 抖音现签要 2.5 秒起，先让 B 站把屏铺满，不然整条流卡在等签名。
     */
    fun loadVideo(refresh: Boolean = false) {
        val st = read()
        if (!refresh && st.discoverVideo.isNotEmpty() && System.currentTimeMillis() - lastVideoLoadAt < 300_000L) {
            YLog.i("discover", "视频流 5 分钟内加载过，复用现有列表（不打断正在看的那条）")
            return
        }
        lastVideoLoadAt = System.currentTimeMillis()
        write { it.copy(discoverLoading = !refresh, discoverRefreshing = refresh) }
        scope.launch {
            val videos = com.yanchi.music.data.source.SourceRegistry.videos()
            val fast = videos.filter { !it.feedIsSlow }
            val slow = videos.filter { it.feedIsSlow }

            val first = fast.flatMap { v ->
                runCatching { v.feed(0, 20) }.getOrElse { e ->
                    YLog.w("discover", "视频流首屏 ${v.id} 失败：${e.message}")
                    emptyList()
                }
            }
            // 一个快源都没有、慢源还在后头时，先别用空列表把已有内容冲掉
            if (first.isNotEmpty() || slow.isEmpty()) {
                write {
                    it.copy(
                        discoverVideo = dedupVideo(first),
                        discoverVideoPage = 0,
                        discoverLoading = false,
                        discoverRefreshing = false,
                        discoverHasMore = true,
                    )
                }
            }
            YLog.i("discover", "视频流首屏 ${first.size} 条（${fast.size} 个快源）")
            warnUnknownSources(first, "视频流首屏")
            Bus.publish(Topic.VIDEO_FEED, VideoFeedPayload(first.size, first.size, 0), from = "vm")

            for (v in slow) {
                val part = runCatching { v.feed(0, 20) }.getOrElse { e ->
                    YLog.w("discover", "视频流首屏 ${v.id} 失败：${e.message}")
                    emptyList()
                }
                if (part.isEmpty()) continue
                val merged = dedupVideo(read().discoverVideo + part)
                write {
                    it.copy(
                        discoverVideo = merged,
                        discoverVideoPage = 0,
                        discoverLoading = false,
                        discoverRefreshing = false,
                    )
                }
                YLog.i("discover", "视频流首屏合计 ${merged.size} 条（后补 ${v.id} ${part.size} 条）")
                warnUnknownSources(part, "视频流后补 ${v.id}")
            }
            write { it.copy(discoverLoading = false, discoverRefreshing = false, discoverHasMore = true) }

            // 0.24.9：这里原来会「停 2.5 秒再预热一条评论签名」。真机日志（14:41）显示
            // 首屏预热、切页拉评论、主页取数三条链各抢一次常驻签名页，互相 loadUrl 打断，
            // 结果 6 次现签 5 次「页面没发出 comment/list」超时，唯一成功那次 14.4 秒。
            // 预付的这次预热几乎总是白花，还占着签名页不放 —— 直接取消，评论改为开面板才拉。
        }
    }

    /** 视频流翻页：每个开着的视频源各来一页（慢源 fresh=true 换一批），去重后追加 */
    fun loadMoreVideo() {
        val st = read()
        if (st.discoverLoading || st.discoverRefreshing || !st.discoverHasMore) return
        write { it.copy(discoverLoading = true) }
        scope.launch {
            val page = st.discoverVideoPage + 1
            val videos = com.yanchi.music.data.source.SourceRegistry.videos()
            val fetched = videos.map { v ->
                // fresh = true 是给「换一批」式源的：签名可以复用，内容不行。
                // 抖音不带它就是 30 分钟前同一批 12 条，去重后一条都进不来（滚到底不加载）。
                runCatching { v.feed(page, 20, fresh = true) }.getOrElse { e ->
                    YLog.w("discover", "视频流第 $page 页 ${v.id} 失败：${e.message}")
                    emptyList()
                }
            }
            val incoming = fetched.flatten()
            val added = dedupVideo(incoming).filter { item -> read().discoverVideo.none { it.id == item.id } }
            val total = read().discoverVideo.size + added.size
            write {
                it.copy(
                    discoverVideo = it.discoverVideo + added,
                    discoverVideoPage = page,
                    discoverLoading = false,
                    // 任意一个源这一轮还能出东西，就算还有下一页
                    discoverHasMore = incoming.isNotEmpty(),
                )
            }
            YLog.i("discover", "视频流第 $page 页 +${added.size}，共 $total 条（${videos.size} 个源）")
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
