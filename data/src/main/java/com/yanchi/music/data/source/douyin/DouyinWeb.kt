package com.yanchi.music.data.source.douyin

/**
 * 抖音「借页面身份」的对外门面。
 *
 * 原来这一坨全在 `:core` 的 `HiddenWeb` 里（1,329 行，其中 1,000 行是抖音专属的），
 * `:core` 是基础设施，不该知道抖音的 `module_id=3003101`、`a_bogus` 绑不绑 query。
 * 现在 `:core` 只留容器与工厂（`HiddenShell`）和通用 grab（`HiddenWeb`），
 * 站点知识全回到源层：
 *
 *  - [DySignPool] 签名池 + 原生复放（30 分钟复用）
 *  - [DyFeed]     推荐流：先零开页，池里没签名才开页现签
 *  - [DyPage]     通用「开页截签名 URL → 复放」（评论 / 主页 / 单条作品）
 *  - [DyPosts]    投稿翻页（a_bogus 绑整条 query，只能滚页面收）
 *  - [DySearch]   搜索（a_bogus 绑 keyword，只能开页）
 *  - [DyProbe]    自定义 hook 的手动调试（设置页用）
 */
object DouyinWeb {

    /** 签名统一 30 分钟 */
    const val SIGN_TTL_MS = DySignPool.TTL_MS

    /**
     * 推荐流原始 JSON。
     * @param force 强制重抓（用户点「重试/重签」）
     * @param fresh 不吃 body 缓存但仍走签名池（翻页用：签名能复用，内容不能）
     */
    suspend fun feedJson(count: Int = 20, force: Boolean = false, fresh: Boolean = false): String? =
        DyFeed.json(count, force, fresh)

    /** 需要页面上下文的接口：给页面 URL 和 URL 片段，拿 (签名 URL, 响应体, 方法) */
    suspend fun signed(
        pageUrl: String,
        matches: List<String>,
        waitMs: Long = 30_000,
        clickJs: String? = null,
        ua: String? = null,
        /** 走桌面 UA 冷页面（评论/回复专用，见 [DyPage.signed]） */
        desktop: Boolean = false,
    ): Triple<String, String, String>? = DyPage.signed(pageUrl, matches, waitMs, clickJs, ua, desktop)

    /** 搜索原始 JSON（`kind` = video / general） */
    suspend fun searchJson(keyword: String, kind: String = "video", waitMs: Long = 22_000): String? =
        DySearch.json(keyword, kind, waitMs)

    /** 投稿翻页：滚作者主页收 `max_cursor` 签名页，返回存成功的页数 */
    suspend fun collectPosts(secUid: String, want: Int = 3, waitMs: Long = 30_000): Int? =
        DyPosts.collect(secUid, want, waitMs)

    /** 手动跑一份现签脚本（设置页诊断用） */
    suspend fun probe(
        js: String,
        seconds: Int = 40,
        ua: String? = null,
        pageUrl: String = "https://www.douyin.com/?recommend=1",
    ): String = DyProbe.run(js, seconds, ua, pageUrl)

    /** 30 分钟内可用的签名（[key] 是 URL 片段，如 `comment/list`、`post:<secUid>:<cursor>`） */
    fun pooled(key: String): DySignPool.Sign? = DySignPool.get(key)

    /** 一条抖音请求的原生复放：GET 原样；POST 补头 + 空 body */
    suspend fun replay(
        url: String,
        method: String = "GET",
        ua: String = com.yanchi.music.core.network.Http.UA,
        cookie: String = "",
        referer: String = "https://www.douyin.com/",
    ): String? = DySignPool.replay(url, method, ua, cookie, referer)
}
