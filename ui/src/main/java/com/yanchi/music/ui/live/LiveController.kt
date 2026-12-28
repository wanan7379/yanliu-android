package com.yanchi.music.ui.live

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.live.LiveHub
import com.yanchi.music.ui.UiState
import kotlinx.coroutines.CoroutineScope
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

    /** 首屏 / 换一批。refresh=true 回到第 0 页重新拿（推荐流是「换一批」语义） */
    fun load(refresh: Boolean = false) {
        if (inFlight) return
        inFlight = true
        val st = read()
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
                    st.liveParent.isNotBlank() && q.isBlank() -> LiveHub.byArea(st.liveParent, st.liveArea, page)
                    q.isBlank() -> LiveHub.recommend(page)
                    else -> LiveHub.search(q, page)
                }
            } catch (e: Throwable) {
                YLog.w("live", "首屏失败：${e.javaClass.simpleName} ${e.message}")
                null
            }
            write {
                it.copy(
                    liveRooms = feed?.rooms ?: it.liveRooms,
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
        if (st.liveLoading || st.liveRefreshing || !st.liveHasMore) return
        inFlight = true
        write { it.copy(liveLoading = true) }
        scope.launch {
            val page = st.livePage + 1
            val q = st.liveQuery
            val feed = try {
                when {
                    st.liveParent.isNotBlank() && q.isBlank() -> LiveHub.byArea(st.liveParent, st.liveArea, page)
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
                    liveRooms = it.liveRooms + fresh,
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
        write { it.copy(liveQuery = kw, liveRooms = emptyList(), livePage = 0, liveError = null) }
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
        if (cur.liveParent == parentId && cur.liveArea.isBlank()) return
        write {
            it.copy(
                liveParent = parentId, liveArea = "", liveRooms = emptyList(),
                livePage = 0, liveQuery = "", liveError = null,
            )
        }
        load(refresh = true)
    }

    /** 点二级分区 chip；空 = 这个一级下的全部 */
    fun selectArea(areaId: String) {
        val cur = read()
        if (cur.liveArea == areaId) return
        write { it.copy(liveArea = areaId, liveRooms = emptyList(), livePage = 0, liveError = null) }
        load(refresh = true)
    }

    fun clearSearch() {
        if (read().liveQuery.isBlank()) return
        LiveHub.reset("search|${read().liveQuery}")
        write { it.copy(liveQuery = "", liveRooms = emptyList(), livePage = 0, liveError = null) }
        load(refresh = true)
    }
}
