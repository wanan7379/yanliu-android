package com.yanchi.music.ui.live

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.live.LiveFollowRules
import com.yanchi.music.data.live.LiveHub
import com.yanchi.music.data.local.LiveFollows
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LiveState
import com.yanchi.music.ui.Notice
import com.yanchi.music.ui.NoticeKind
import com.yanchi.music.ui.UiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 直播页的编排。**只跟 [LiveHub] 说话**，不认 `BilibiliLiveSource`
 * （念澄 2026-12-27：所有内容源都要经过中间层，UI 不指定源）。
 *
 * 三种动作：首屏 / 换一批+翻页 / 搜索。搜索结果与推荐流共用同一个列表槽
 * （`liveQuery` 区分是谁），这样「搜完清空关键词就回到推荐」不用存两份。
 */
class LiveController(
    private val scope: CoroutineScope,
    private val read: () -> UiState,
    private val write: ((UiState) -> UiState) -> Unit,
) {

    private var inFlight = false
    private var followInFlight = false
    private var foreground = false
    private var pollJob: Job? = null

    /** 首屏 / 换一批。refresh=true 回到第 0 页重新拿（推荐流是「换一批」语义） */
    fun load(refresh: Boolean = false) {
        if (inFlight) return
        val st = read()
        if (st.liveFollowSelected && st.liveQuery.isBlank()) {
            refreshFollowed()
            return
        }
        inFlight = true
        write {
            it.copy(
                liveLoading = !refresh && it.liveRooms.isEmpty(),
                liveRefreshing = refresh || it.liveRooms.isNotEmpty(),
                liveError = null,
            )
        }
        scope.launch {
            val page = if (refresh) 0 else 0
            val q = st.liveQuery
            // 三路：选了分区就按分区要（搜索优先，搜的时候不该被分区卡住）→ 搜索 → 全站推荐
            val feed = try {
                when {
                    st.liveParent.isNotBlank() && q.isBlank() ->
                        LiveHub.byArea(st.liveParent, st.liveArea, page, sort = st.liveSort)
                    q.isBlank() -> LiveHub.recommend(page)
                    else -> LiveHub.search(q, page)
                }
            } catch (e: Throwable) {
                YLog.w("live", "首屏失败：${e.javaClass.simpleName} ${e.message}")
                null
            }
            write {
                it.copy(
                    liveRooms = feed?.rooms?.let { r -> LiveHub.displayOrder(r) } ?: it.liveRooms,
                    liveAnswered = feed?.answered ?: it.liveAnswered,
                    livePage = page,
                    liveHasMore = feed?.hasMore ?: false,
                    liveLoading = false,
                    liveRefreshing = false,
                    liveError = when {
                        feed == null -> "直播列表没读到（网络或源被关掉了）"
                        // 全空时别再写「这个源」：模拟器上三个源都空，文案还指着一个源（0.24.4）
                        feed.rooms.isEmpty() -> feed.issues.firstOrNull()?.detail ?: when {
                            feed.asked <= 1 -> "这个源现在没有直播间在播"
                            feed.asked <= 4 -> "问过的 ${feed.asked} 个直播源都没有直播间在播"
                            else -> "问过的 ${feed.asked} 个直播源都没有直播间在播，换一批或稍后再试"
                        }
                        else -> null
                    },
                )
            }
            if (feed != null) {
                YLog.i("live", "首屏 ${feed.rooms.size} 条（来源 ${feed.answered.joinToString()}）关键词=${q.ifBlank { "推荐" }}")
            }
            inFlight = false
        }
    }

    /** 触底续页：推荐流是 page+1，搜索也是 page+1 */
    fun loadMore() {
        if (inFlight) return
        val st = read()
        if (st.liveFollowSelected && st.liveQuery.isBlank()) return
        if (st.liveLoading || st.liveRefreshing || !st.liveHasMore) return
        inFlight = true
        write { it.copy(liveLoading = true) }
        scope.launch {
            val page = st.livePage + 1
            val q = st.liveQuery
            val feed = try {
                when {
                    st.liveParent.isNotBlank() && q.isBlank() ->
                        LiveHub.byArea(st.liveParent, st.liveArea, page, sort = st.liveSort)
                    q.isBlank() -> LiveHub.recommend(page)
                    else -> LiveHub.search(q, page)
                }
            } catch (e: Throwable) {
                YLog.w("live", "第 ${page + 1} 页失败：${e.javaClass.simpleName} ${e.message}")
                null
            }
            val fresh = feed?.rooms.orEmpty().filter { r -> read().liveRooms.none { it.sourceId == r.sourceId && it.id == r.id } }
            write {
                it.copy(
                    // 续页也要重排：第 2 页里正在开播的房间不该排在首页那批轮播房后面
                    liveRooms = LiveHub.displayOrder(it.liveRooms + fresh),
                    liveAnswered = (it.liveAnswered + feed?.answered.orEmpty()).distinct(),
                    livePage = page,
                    liveHasMore = (feed?.hasMore ?: false) && fresh.isNotEmpty(),
                    liveLoading = false,
                    liveError = if (fresh.isEmpty()) "没有更多直播间了" else it.liveError,
                )
            }
            YLog.i("live", "第 ${page + 1} 页 +${fresh.size}，共 ${read().liveRooms.size} 条")
            inFlight = false
        }
    }

    /** 搜直播间。空词 = 清掉搜索回到推荐 */
    fun search(q: String) {
        val kw = q.trim()
        if (kw.isEmpty()) {
            clearSearch()
            return
        }
        // 直播搜索历史跟音乐搜索同一份存储、不同 scope（搜直播间 ≠ 搜歌名）
        com.yanchi.music.data.local.SearchHistory.add(kw, com.yanchi.music.data.local.SearchHistory.LIVE)
        write {
            it.copy(
                liveQuery = kw, liveRooms = emptyList(), liveAnswered = emptyList(),
                livePage = 0, liveError = null,
            )
        }
        load(refresh = true)
    }

    /**
     * 分区树 6 小时过期。
     *
     * 以前只看 `liveAreas` 空不空，非空就 return —— 进程内永不过期，等于新分区
     * （某个新游戏上线、站方加一个二级）要等重启 App 才看得到。
     * 分区树一次请求拿到全部（B 站 141 KB / 虎牙四页），6 小时重拉一次代价可以忽略。
     */
    private val AREA_TTL_MS = 6 * 60 * 60 * 1000L

    fun loadAreas() {
        val cur = read()
        val fresh = cur.liveAreas.isNotEmpty() &&
            System.currentTimeMillis() - cur.liveAreasAt in 0 until AREA_TTL_MS
        if (fresh) return
        scope.launch {
            val areas = runCatching { LiveHub.areas() }.getOrElse { e ->
                YLog.w("live", "分区树失败：${e.javaClass.simpleName} ${e.message}")
                emptyList()
            }
            if (areas.isNotEmpty()) {
                write { it.copy(liveAreas = areas, liveAreasAt = System.currentTimeMillis()) }
                YLog.i("live", "分区树 源 ${areas.map { it.sourceId }.filter { s -> s.isNotBlank() }.distinct()} -> ${areas.size} 个")
            } else if (cur.liveAreas.isEmpty()) {
                write { it.copy(liveAreas = emptyList()) }
            }
            // 拉失败时不清旧的：网络抖一下不该把已经画出来的 chip 那一排抹掉
        }
    }

    /** 点一级分区 chip；空 = 回到全站推荐。点「全站」时才把二级清掉 */
    fun selectParent(parentId: String) {
        val cur = read()
        if (cur.liveParent == parentId && cur.liveArea.isBlank() && !cur.liveFollowSelected) return
        write {
            it.copy(
                liveParent = parentId, liveArea = "", liveRooms = emptyList(),
                liveAnswered = emptyList(), livePage = 0, liveQuery = "", liveError = null,
                liveFollowSelected = false,
            )
        }
        load(refresh = true)
    }

    /** 点二级分区 chip；空 = 这个一级下的全部 */
    fun selectArea(areaId: String) {
        val cur = read()
        if (cur.liveArea == areaId && !cur.liveFollowSelected) return
        write {
            it.copy(
                liveArea = areaId, liveRooms = emptyList(), liveAnswered = emptyList(),
                livePage = 0, liveError = null, liveFollowSelected = false,
            )
        }
        load(refresh = true)
    }

    /** 切分区排序（人气 / 最新）。清空列表重拉第 0 页；不支持的源由 LiveHub/源保持默认 */
    fun selectSort(sort: String) {
        val cur = read()
        if (cur.liveSort == sort) return
        write {
            it.copy(
                liveSort = sort,
                liveRooms = emptyList(),
                liveAnswered = emptyList(),
                livePage = 0,
                liveError = null,
            )
        }
        YLog.i("live", "分区排序 -> $sort")
        load(refresh = true)
    }

    fun clearSearch() {
        if (read().liveQuery.isBlank()) return
        LiveHub.reset("search|${read().liveQuery}")
        write {
            it.copy(
                liveQuery = "", liveRooms = emptyList(), liveAnswered = emptyList(),
                livePage = 0, liveError = null,
            )
        }
        load(refresh = true)
    }

    // ==== 关注主播 + 前台开播轮询 ====

    /** 切到「关注」分组：本地表先画出来，再 best-effort 同步站点关注列表 */
    fun selectFollow() {
        refreshFollowed()
    }

    private fun refreshFollowed() {
        if (followInFlight) return
        followInFlight = true
        val local = LiveFollows.rooms()
        write {
            it.copy(
                liveFollowSelected = true,
                liveQuery = "",
                liveParent = "",
                liveArea = "",
                liveRooms = emptyList(),
                liveAnswered = emptyList(),
                livePage = 0,
                liveHasMore = false,
                liveError = null,
                liveFollowed = local,
                liveFollowKeys = LiveFollows.keys(),
                liveLoading = local.isEmpty(),
                liveRefreshing = local.isNotEmpty(),
            )
        }
        scope.launch {
            val remote = runCatching { LiveHub.followed() }.getOrElse { e ->
                YLog.w("live", "关注列表同步失败：${e.javaClass.simpleName} ${e.message}")
                null
            }
            val merged = if (remote == null) LiveFollows.rooms() else LiveFollows.syncRemote(remote)
            write { cur ->
                val stillFollow = cur.liveFollowSelected && cur.liveQuery.isBlank()
                cur.copy(
                    liveFollowed = merged,
                    liveFollowKeys = LiveFollows.keys(),
                    liveLoading = if (stillFollow) false else cur.liveLoading,
                    liveRefreshing = if (stillFollow) false else cur.liveRefreshing,
                )
            }
            YLog.i(
                "live",
                "关注列表 本地 ${local.size} 条，远端 ${remote?.size?.toString() ?: "失败"} 条 -> ${merged.size}",
            )
            followInFlight = false
        }
    }

    /** 关注 / 取消关注：本地表立即生效并落盘，站点同步失败不回滚（best-effort） */
    fun toggleFollow(room: LiveRoom) {
        val key = LiveFollowRules.key(room)
        val on = key !in LiveFollows.keys()
        LiveFollows.set(room, on)
        write {
            it.copy(
                liveFollowed = LiveFollows.rooms(),
                liveFollowKeys = LiveFollows.keys(),
            )
        }
        YLog.i("live", "${if (on) "关注" else "取消关注"} ${room.sourceId}/${room.id} ${room.anchor}（本地已落）")
        scope.launch {
            val ok = runCatching { LiveHub.setFollow(room, on) }.getOrElse { e ->
                YLog.w("live", "关注同步抛错 ${room.sourceId}/${room.id}：${e.javaClass.simpleName} ${e.message}")
                false
            }
            YLog.i(
                "live",
                "关注同步 ${room.sourceId}/${room.id} ${if (on) "关注" else "取关"} -> " +
                    if (ok) "站点已同步" else "站点未同步（本地仍保留）",
            )
        }
    }

    /**
     * App 是否在前台。只在前台每 2 分钟问一次「已关注的主播谁在播」，
     * 从 OFF 明确变 ON 时弹一条应用内提示（不做系统通知）。
     */
    fun setForeground(on: Boolean) {
        if (foreground == on) return
        foreground = on
        pollJob?.cancel()
        pollJob = null
        if (!on) return
        pollJob = scope.launch {
            while (isActive) {
                pollFollowsOnce()
                delay(POLL_INTERVAL_MS)
            }
        }
        YLog.i("live", "前台开播轮询已启动（每 ${POLL_INTERVAL_MS / 1000}s 一次）")
    }

    private suspend fun pollFollowsOnce() {
        val follows = LiveFollowRules.merge(LiveFollows.rooms(), read().liveFollowed)
        if (follows.isEmpty()) return
        val previous = LiveFollows.liveFlags()
        val current = LinkedHashMap<String, Boolean>()
        val states = LinkedHashMap<String, LiveState>()
        for (room in follows) {
            val st = runCatching { LiveHub.state(room) }.getOrNull() ?: continue
            val live = st.isLive ?: continue
            val k = LiveFollowRules.key(room)
            current[k] = live
            states[k] = st
        }
        if (current.isEmpty()) return
        val started = LiveFollowRules.started(previous, current)
        val changed = LiveFollows.noteLive(current, started, System.currentTimeMillis(), states)
        if (changed) {
            write {
                it.copy(
                    liveFollowed = LiveFollows.rooms(),
                    liveFollowKeys = LiveFollows.keys(),
                )
            }
        }
        if (started.isNotEmpty()) {
            alertStarted(follows.filter { LiveFollowRules.key(it) in started })
        }
    }

    private suspend fun alertStarted(hits: List<LiveRoom>) {
        if (hits.isEmpty()) return
        val name = hits.first().anchor.ifBlank { hits.first().title }.ifBlank { "关注的主播" }
        val text = if (hits.size == 1) "$name 开播了" else "$name 等 ${hits.size} 位主播开播了"
        val n = Notice(NoticeKind.Info, text)
        // NoticeBar 按 notice 实例触发；同文案连续两次时先清空再写，保证第二次也能弹出来
        if (read().notice == n) {
            write { it.copy(notice = null) }
            delay(80)
        }
        write { it.copy(notice = n) }
        YLog.i("live", "开播提醒：$text")
    }

    private companion object {
        const val POLL_INTERVAL_MS = 120_000L
    }
}
