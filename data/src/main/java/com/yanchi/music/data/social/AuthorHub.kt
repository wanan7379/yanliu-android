package com.yanchi.music.data.social

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.discover.SourceIssue
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.SpaceUser
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.source.bilibili.BilibiliSource
import com.yanchi.music.data.source.douyin.DouyinSocial
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * 作者主页的键。B 站按 mid，抖音按 sec_uid —— 对中间层来说只是「哪个站的谁」。
 */
sealed interface AuthorKey {
    val cacheId: String
    val fallbackName: String

    data class Bili(val mid: Long, override val fallbackName: String = "") : AuthorKey {
        override val cacheId: String get() = "bili:$mid"
    }

    data class Douyin(val secUid: String, override val fallbackName: String = "") : AuthorKey {
        override val cacheId: String get() = "dy:$secUid"
    }
}

/**
 * 中间层吐给界面的一屏作者主页。UI 只认这个结构，不需要知道底下是 B 站还是抖音。
 *
 * 和 [com.yanchi.music.data.discover.Paged] 一个思路：**失败用 [issues] 说话，不用字符串约定**；
 * 「没读到」与「确实 0 条」用 [posts] 的 null / 空列表区分，界面不必再猜。
 */
data class AuthorSpace(
    val user: SpaceUser?,
    /** null = 这次没读到；空列表 = 读到了、这个作者确实没作品 */
    val posts: List<MvItem>?,
    val hasMore: Boolean = false,
    /**
     * 这个作者一共有多少投稿（B 站是 `data.page.count`；抖音接口没给，留 null）。
     * 界面上「投稿 N」显示它，不再拿「已加载几条」冒充总数 —— 第一页 20 条写「投稿 20+」
     * 会让人以为这个 UP 只发了 20 个视频。
     */
    val total: Long? = null,
    /** 抖音续页游标（B 站用页码，不看这个） */
    val nextCursor: Long = 0L,
    val issues: List<SourceIssue> = emptyList(),
    /** 该站接口族的风控冷却剩余毫秒（0 = 没在冷却） */
    val coolLeftMs: Long = 0L,
    /** 这一屏是缓存给的（没有再打站点） */
    val fromCache: Boolean = false,
    /**
     * 这一屏是谁给的（`"bilibili"` / `"soda"`…）。
     *
     * 界面**不许自己拿「有没有 secUid」去猜源**（0.24.0 之前 `AuthorSpaceScreen` 就是
     * `if (dy != null) "soda" else "bilibili"` 这么猜的）。哪一家给的由这一层告诉它。
     */
    val sourceId: String = "",
) {
    val empty: Boolean get() = user == null && posts.isNullOrEmpty()
}

/**
 * 作者 / 社交数据的中间层。**所有「作者主页」都从这里进，界面不许再自己 `as? BilibiliSource`。**
 *
 * 为什么需要它（念澄 2026-12-27 指出的缺口）：
 * - 以前 `AuthorSpaceScreen` 自己去注册表里翻出 `BilibiliSource`，再自己处理风控、自己拼文案、
 *   自己决定「要不要重试」。抖音那条又抄了一遍同样的流程 —— 两套逻辑，两种失败文案，
 *   连「第二次打开会不会又打一遍接口」这种问题都要在两处各答一次。
 * - 首页、视频流头像、评论头像、视频作者名都能点进作者主页，走老写法等于每加一个入口就多一份
 *   风控处理；中间层只有一个入口，缓存 / 节流 / 冷却 / 文案都在这里收口。
 *
 * 这一层做四件事：
 * 1) **统一格式**：B 站 `SpaceBoard`（用户 + 投稿）与抖音 `DouyinSocial`（资料 + 作品）都归一成 [AuthorSpace]。
 * 2) **短期缓存**：同一个作者 [TTL_MS] 内重复打开直接用缓存 —— 这是「第二次打开必触发风控」的正解：
 *    不是再调一次重试间隔，而是压根别再打一遍三条接口。
 * 3) **同 key 串行**：两个入口（视频流头像 / 评论区头像）几乎同时点进来时，只让第一个真打接口，
 *    第二个等它完事直接吃缓存，不会两条并发把风控额度一次烧光。
 * 4) **失败归一**：各源的异常 → [SourceIssue]（label + detail），界面按 label 显示，不解析字符串。
 *
 * 不做什么：不编数据、不把失败当空列表、不在冷却里偷偷重试（重试由界面的倒计时发起，
 * 且只允许一次 —— 每次重试都会给站点那族再加一次 strike）。
 */
object AuthorHub {

    /** 缓存多久：短到能拿到新投稿，长到「退出再进」不会重复打接口 */
    private const val TTL_MS = 4 * 60 * 1000L

    /** 最多记住多少个作者（LRU，按访问顺序淘汰） */
    private const val MAX_KEYS = 24

    private data class Hit(val at: Long, val space: AuthorSpace)

    private val cache = object : LinkedHashMap<String, Hit>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Hit>?): Boolean =
            size > MAX_KEYS
    }

    private val locks = ConcurrentHashMap<String, Mutex>()

    /** 打开作者主页第一屏。force = 用户点了刷新 / 冷却到点自动重试：绕过缓存，但不绕过站点冷却。 */
    suspend fun open(key: AuthorKey, force: Boolean = false): AuthorSpace = lock(key) {
        if (!force) {
            cached(key.cacheId)?.let { return@lock it }
            // 以前写的是「缓存没命中（TTL 内应该命中，没命中说明没写过或已被覆盖）」——
            // 第一次进一个作者页本来就没缓存，这句在真机日志里满屏，排查 412 时被它带偏过。
            // 现在只说事实：这里就是没有可用的缓存，去源里取。
            YLog.i("hub/social", "${key.cacheId} 无可用缓存（首次进入或超 4 分钟），去源里取")
        }
        val space = load(key)
        // 这次没读到投稿：别把已经拿到的那一屏覆盖成 0 条。
        // 2026-12-27 21:17 真机日志：21:17:26 拿到 12 条，21:17:34 同 mid 再进来撞 HTTP 412，
        // 「资料=读到 投稿=空」直接盖掉缓存 —— 之后 4 分钟里每次进页面都是 0 条，
        // 用户看到的就是「第二次获取投稿数量失效」。界面那句「成功才覆盖」只保住了同一次会话，
        // 新开一次页面就全靠缓存，缓存脏了就只能干等 TTL 过期。
        if (space.posts == null) {
            val old = peek(key.cacheId)
            if (old != null && old.space.posts != null) {
                YLog.i(
                    "hub/social",
                    "${key.cacheId} 这次投稿没读到（${space.issues.size} 个问题），回落到缓存 ${old.space.posts.size} 条",
                )
                return@lock old.space.copy(
                    issues = space.issues,
                    coolLeftMs = space.coolLeftMs,
                    fromCache = true,
                )
            }
        }
        remember(key.cacheId, space)
        space
    }

    /**
     * 续一页。`page` 是 B 站的页号（0 起）；抖音传 `cursor`。
     * 失败不写缓存 —— 下一页本来就不该覆盖已经拿到的上一页。
     */
    suspend fun more(key: AuthorKey, page: Int, cursor: Long = 0L): AuthorSpace = lock(key) {
        when (key) {
            is AuthorKey.Bili -> biliMore(key, page)
            is AuthorKey.Douyin -> douyinMore(key, cursor)
        }
    }

    /** 源被关掉 / 退出登录 / 用户清缓存时调一下，别让旧数据顶着 */
    fun forget(key: AuthorKey? = null) {
        synchronized(cache) {
            if (key == null) cache.clear() else cache.remove(key.cacheId)
        }
    }

    // ---------------- 内部 ----------------

    private suspend fun lock(key: AuthorKey, block: suspend () -> AuthorSpace): AuthorSpace =
        locks.getOrPut(key.cacheId) { Mutex() }.withLock { block() }

    private fun cached(id: String): AuthorSpace? = peek(id)?.space?.copy(fromCache = true)

    /** 取原始命中（不设 fromCache），给「这次没读到就回落缓存」用 */
    private fun peek(id: String): Hit? = synchronized(cache) {
        val hit = cache[id] ?: return null
        if (System.currentTimeMillis() - hit.at > TTL_MS) {
            cache.remove(id)
            return null
        }
        hit
    }

    private fun remember(id: String, space: AuthorSpace) {
        // 全空的一屏不进缓存：那是风控/网络问题，缓存它等于把故障固化 4 分钟
        if (space.empty) return
        // 投稿这次没读到也不进缓存：哪怕资料读到了。缓存住「有头像没作品」等于让
        // 用户以为这个作者真没作品，且 TTL 内再进页面都拿不到投稿（见 open 里的真机日志）。
        if (space.posts == null) return
        synchronized(cache) { cache[id] = Hit(System.currentTimeMillis(), space.copy(fromCache = false)) }
    }

    private suspend fun load(key: AuthorKey): AuthorSpace = when (key) {
        is AuthorKey.Bili -> biliFirst(key)
        is AuthorKey.Douyin -> douyinFirst(key)
    }

    /** 注册表里现找 B 站源：用户把 B 站关掉或换主力源时，这里跟着变，不在别处写死 */
    private fun biliSource(): BilibiliSource? =
        (SourceRegistry.primary(com.yanchi.music.core.source.SourceSlot.VIDEO) as? BilibiliSource)
            ?: (SourceRegistry.enabled(MediaKind.VIDEO).firstOrNull { it is BilibiliSource } as? BilibiliSource)

    private suspend fun biliFirst(key: AuthorKey.Bili): AuthorSpace {
        val src = biliSource()
        if (src == null) {
            YLog.w("hub/social", "bili mid=${key.mid} 视频源不可用（B 站被关或没注册）")
            return AuthorSpace(
                null, null,
                issues = listOf(SourceIssue("bilibili", "B站", "源已关闭", "B 站在「内容源」里被关掉了，作者主页取不到数据")),
                sourceId = "bilibili",
            )
        }
        val b = src.spaceBoard(key.mid)
        val issues = ArrayList<SourceIssue>(2)
        if (b.user == null) {
            issues += SourceIssue(
                "bilibili", "B站",
                if (b.coolLeftMs > 0) "风控冷却" else "网络/风控",
                b.infoError ?: "账号信息没读到（原因未知，详见运行日志）",
            )
        }
        if (b.videos == null) {
            issues += SourceIssue(
                "bilibili", "B站",
                if (b.coolLeftMs > 0) "风控冷却" else "接口没给",
                b.videosError ?: "投稿没读到（原因未知，详见运行日志）",
            )
        }
        val fetched = b.videos?.size ?: 0
        val hasMore = (b.total ?: 0L) > fetched
        YLog.i(
            "hub/social",
            "bili mid=${key.mid} -> 资料=${if (b.user != null) "有" else "空"} 投稿=$fetched/${b.total ?: "?"} " +
                "hasMore=$hasMore 冷却=${b.coolLeftMs}ms 问题=${issues.size}",
        )
        return AuthorSpace(
            user = b.user,
            posts = b.videos,
            hasMore = hasMore,
            total = b.total,
            issues = issues,
            coolLeftMs = b.coolLeftMs,
            sourceId = "bilibili",
        )
    }

    private suspend fun biliMore(key: AuthorKey.Bili, page: Int): AuthorSpace {
        val src = biliSource() ?: return AuthorSpace(
            null, null,
            issues = listOf(SourceIssue("bilibili", "B站", "源已关闭", "B 站被关掉了")),
            sourceId = "bilibili",
        )
        val pg = src.spaceVideosOr(key.mid, page, 20)
        val issue = pg.error?.let {
            SourceIssue("bilibili", "B站", if (it.contains("冷却")) "风控冷却" else "接口没给", it)
        }
        val got = pg.items?.size ?: 0
        val hasMore = (pg.total ?: 0L) > (page + 1).toLong() * 20
        return AuthorSpace(
            user = null,
            posts = pg.items,
            hasMore = hasMore,
            total = pg.total,
            issues = listOfNotNull(issue),
            coolLeftMs = src.coolLeftMsNow(),
            sourceId = "bilibili",
        )
    }

    private suspend fun douyinFirst(key: AuthorKey.Douyin): AuthorSpace {
        val ds = DouyinSocial
        val u = runCatching { ds.profile(key.secUid) }.getOrNull()
        val p = runCatching { ds.posts(key.secUid) }.getOrNull()
        val issues = ArrayList<SourceIssue>(2)
        if (u == null) {
            issues += SourceIssue("soda", "抖音", "签名没截到", "抖音资料没读到：签名 URL 没截到（WebView 没跑起来或风控）")
        }
        if (p == null) {
            issues += SourceIssue("soda", "抖音", "签名没截到", "抖音投稿没读到：签名 URL 没截到（WebView 没跑起来或风控）")
        } else if (p.items.isEmpty()) {
            issues += SourceIssue("soda", "抖音", "没有结果", "抖音主页读到了，但投稿一条都没返回（可能确实 0 作品）")
        }
        return AuthorSpace(
            user = u,
            posts = p?.items,
            hasMore = p?.hasMore ?: false,
            nextCursor = p?.nextCursor ?: 0L,
            issues = issues,
            sourceId = "soda",
        )
    }

    private suspend fun douyinMore(key: AuthorKey.Douyin, cursor: Long): AuthorSpace {
        val p = runCatching { DouyinSocial.posts(key.secUid, cursor) }.getOrNull()
            ?: return AuthorSpace(null, null, issues = listOf(
                SourceIssue("soda", "抖音", "签名没截到", "抖音投稿第 2 页没截到 cursor=$cursor，已停在第一页"),
            ), sourceId = "soda")
        return AuthorSpace(
            null, p.items, hasMore = p.hasMore, nextCursor = p.nextCursor, sourceId = "soda",
        )
    }
}
