package com.yanchi.music.data.source.douyin

import android.net.Uri
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.CommentPage
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.SpaceUser
import com.yanchi.music.data.model.VideoComment
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * 抖音评论 / 主页：走「页面现签一次 → 拿签名 URL → 原生复放」。
 *
 * 为什么要绕这一圈：抖音 web 的 `comment/list`、`user/profile/other`、`aweme/post` 都带
 * 214 字符的 `a_bogus`，它是页面自己用 webmssdk 算的。**不复刻算法**（念澄明确拒绝），
 * 也不在 Kotlin 里拼假签名 —— 而是让真页面把它算出来，我们只截这条 URL。
 *
 * 实测（2026-12-15，宿主机 curl 复放，cookie 用 App 里那份登录态）：
 *  - `comment/list` 原样 → 200 / 31,963B / total=10196 / 5 条；
 *  - 把 `cursor=5&count=20` 改掉 → **仍然 200 / status_code=0 / 20 条**，
 *    说明 a_bogus 没有把 cursor/count 算进去 → 拿到一条就能自由翻页，这一步很关键；
 *  - `aweme/post` → 200 / 2,121,734B / 21 条 / has_more=1；
 *  - `user/profile/other` → 200 / 13,121B / 粉丝 7,921,542。
 *
 * 缓存：一条视频的签名 URL 缓存 [URL_TTL_MS]（20 分钟）。过期或复放返回空/风控，
 * 就重新开页面取一次 —— 不重复开页面是省电也是省风控次数。
 */
object DouyinSocial {

    /** 签名缓存：和应用侧签名池统一 30 分钟（[com.yanchi.music.data.source.douyin.DouyinWeb.SIGN_TTL_MS]） */
    private const val URL_TTL_MS = 30 * 60 * 1000L

    /**
     * 评论页不会自己弹评论：得点一下那个评论图标（宿主机实测页面有时 12~20s 才自己发，
     * 有时一直不发）。这里挂一个自循环点击，覆盖二十来秒，点不到也不算失败 ——
     * 只要页面自己发了同样能截到。
     *
     * 0.24.11 前这里只写「`data-e2e` 三个候选 + click()」，日志永远只有一句 `arming`：
     * 按钮到底找没找到、点的是哪个、点完评论区有没有出来，一概没有 —— 真机超时了也只能
     * 看见「页面没发出 comment/list」，等于没证据。现在每轮把「候选数 / 面板在不在」
     * 记进 `window.__ytClickLog`，超时时由 DyPage 的页面特征一起打出来。
     *
     * 候选也从 3 个固定选择器扩成「语义兜底」：`aria-label`/`title`/文本里含「评论」的
     * 可见元素也算。抖音改版换 class 时，data-e2e 会变，但「评论」这两个字不会变。
     */
    private const val CLICK_COMMENT_JS =
        "(function(){if(window.__ytCommentClick)return 'arming';window.__ytCommentClick=1;" +
            "window.__ytClickLog=[];" +
            "function pick(){var out=[];" +
            "['[data-e2e=\"feed-comment-icon\"]','[data-e2e=\"comment-icon\"]','[data-e2e=\"video-comment-icon\"]','[data-e2e*=\"comment\"]']" +
            ".forEach(function(s){try{document.querySelectorAll(s).forEach(function(e){out.push(e)})}catch(e){}});" +
            "try{document.querySelectorAll('[aria-label],[title],div,span,button').forEach(function(e){" +
            "var a=(e.getAttribute&&(e.getAttribute('aria-label')||e.getAttribute('title')))||'';" +
            "var t=(e.innerText||'').trim();" +
            "if((a.indexOf('评论')>=0||t==='评论'||/^评论[\\s\\u00b7]*\\d*$/.test(t))&&e.offsetParent!==null)out.push(e);" +
            "})}catch(e){}return out}" +
            "var n=0;var t=setInterval(function(){n++;" +
            "try{var u=[];pick().forEach(function(e){if(u.indexOf(e)<0)u.push(e)});" +
            "var p=document.querySelector('[data-e2e=\"comment-list\"]')||document.querySelector('[class*=\"comment-list\"]');" +
            "if(n<=6){u.slice(0,3).forEach(function(e){try{e.click();" +
            "e.dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true}))}catch(err){}})}" +
            "window.__ytClickLog.push(n+':cand='+u.length+(p?',panel=1':',panel=0'));" +
            "}catch(e){window.__ytClickLog.push(n+':ERR'+e)}" +
            "if(n>12)clearInterval(t);},1500);return 'arming'})()"

    /** 预热（`DouyinSource.warm`）也用它：脚本只写一份，两处共用 */
    fun clickCommentJs(): String = CLICK_COMMENT_JS

    /**
     * 页面里的「展开 N 条回复」：点开它，页面才会自己发 `comment/list/reply`
     * （这条接口的 a_bogus 派生不出来 —— 2026-12-28 宿主机实测：把 `comment/list` 的签名 URL
     * path 改成 `comment/list/reply/` 再补 `comment_id`，服务端回 **200 + 0 字节**，
     * 所以只能截页面自己发的那条）。
     *
     * 桌面版那个按钮**没有** `data-e2e`，就是一个 `<span>展开1条回复</span>`
     * （宿主机同引擎实测，注意「展开」和「1」之间没有空格）。原来只按
     * `data-e2e="comment-reply-expand"` 找，在桌面页上一个都找不到，点了个寂寞。
     * 现在：先试 data-e2e，再按文本正则兜底；按钮可能在视口外，先 `scrollIntoView` 再点。
     */
    private const val CLICK_REPLY =
        "(function(){if(window.__ytReplyClick)return 'arming';window.__ytReplyClick=1;" +
            "window.__ytReplyLog=[];var n=0;var t=setInterval(function(){n++;" +
            "var hit=null;" +
            "try{hit=document.querySelector('[data-e2e=\"comment-reply-expand\"]')" +
            "||document.querySelector('[data-e2e=\"comment-reply\"]')}catch(e){}" +
            "if(!hit){try{document.querySelectorAll('span,div,p,a').forEach(function(e){" +
            "if(!hit&&e.children.length===0&&/^展开\\s*\\d+\\s*条回复$/.test((e.innerText||'').trim()))hit=e;})}catch(e){}}" +
            "if(hit){try{hit.scrollIntoView({block:'center'})}catch(e){}try{hit.click()}catch(e){}" +
            "window.__ytReplyLog.push(n+':click')}else{window.__ytReplyLog.push(n+':none')}" +
            "if(n>=8)clearInterval(t);},1500);return 'arming'})()"

    /** 一条签名 URL + 它的方法（feed 是 POST，其余 GET）+ 截取时间 */
    private class Signed(val url: String, val method: String, val at: Long)

    /**
     * 评论签名**全局一份**。
     *
     * 实测（2026-12-16）：comment/list 的 a_bogus 不绑 aweme_id、不绑 cursor/count、
     * 甚至能拿去签 feed 的 POST —— 换成别的来源的 a_bogus 也 200，删掉 msToken 也 200。
     * 所以不再按 awemeId 缓存（那会让「点 20 条视频评论」现签 20 次），改成一个变量。
     */
    @Volatile
    private var commentSign: Signed? = null

    /** 回复列表的签名 URL 缓存（键 = awemeId:commentId） */
    private val replyUrls = ConcurrentHashMap<String, Signed>()

    /** 投稿：键 = secUid:cursor（Aweme/post 绑整条 query，翻页必须重新截） */
    private val postUrls = ConcurrentHashMap<String, Signed>()

    /** 主页资料：键 = secUid（a_bogus 与 sec_user_id 绑定，不能跨用户复用） */
    private val profileUrls = ConcurrentHashMap<String, Signed>()

    /** 抖音评论一条 = 一个 VideoComment；表情码交给 `DouyinEmotes` 查表 */
    suspend fun comments(awemeId: String, cursor: Long = 0L, count: Int = 20): CommentPage? {
        val body = commentBody(awemeId, cursor, count) ?: return null
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val code = root["status_code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            YLog.w("douyin", "评论 status_code=$code（风控/签名失效）")
            return null
        }
        val list = parseComments(root)
        val total = root["total"]?.jsonPrimitive?.intOrNull ?: list.size
        val hasMore = root["has_more"]?.jsonPrimitive?.let { it.contentOrNull == "true" || it.intOrNull == 1 } ?: false
        val nextCursor = cursor + list.size
        YLog.i("douyin", "评论 aweme=$awemeId cursor=$cursor -> ${list.size} 条 / 共 $total / has_more=$hasMore")
        return CommentPage(
            list = list,
            total = total,
            next = if (hasMore && list.isNotEmpty()) nextCursor else 0L,
            end = !hasMore || list.isEmpty(),
        )
    }

    /** 用户主页资料（`user/profile/other`）：昵称/头像/签名/粉丝/作品数 */
    /**
     * 一条评论下的回复：`aweme/v1/web/comment/list/reply/`。
     *
     * 和评论同一个签名体系，但页面不一定自己去发这条请求，所以两步走：
     *  1. 先拿 comment/list 的签名 URL，把路径换成 `comment/list/reply/`、补 `comment_id` 复放 ——
     *     实测 a_bogus 不参与 cursor/count 的值，路径改写是否同样放行要看 status_code，不认猜；
     *  2. 第 1 步回非 0 就开页面点「展开 N 条回复」，直接截页面自己发的那条。
     * 两步都失败就返回 null，界面写「没读到回复」，不编。
     */
    suspend fun replies(awemeId: String, commentId: String, cursor: Long = 0L, count: Int = 10): CommentPage? {
        val body = replyBody(awemeId, commentId, cursor, count)
        if (body == null) {
            YLog.w("douyin", "回复 aweme=$awemeId comment=$commentId 没拿到（签名/风控）")
            return null
        }
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
        if (root == null) {
            YLog.w("douyin", "回复 aweme=$awemeId comment=$commentId 返回不是 JSON")
            return null
        }
        val code = root["status_code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            YLog.w("douyin", "回复 aweme=$awemeId comment=$commentId status_code=$code")
            return null
        }
        val list = parseComments(root)
        val total = root["total"]?.jsonPrimitive?.intOrNull ?: list.size
        val hasMore = root["has_more"]?.jsonPrimitive?.let { it.contentOrNull == "true" || it.intOrNull == 1 } ?: false
        YLog.i("douyin", "回复 aweme=$awemeId comment=$commentId cursor=$cursor -> ${list.size} 条 / 共 $total / has_more=$hasMore")
        return CommentPage(
            list = list,
            total = total,
            next = if (hasMore && list.isNotEmpty()) cursor + list.size else 0L,
            end = !hasMore || list.isEmpty(),
        )
    }

    suspend fun profile(secUid: String): SpaceUser? {
        var body = signed(profileUrls, secUid, "https://www.douyin.com/user/$secUid",
            listOf("user/profile/other"))?.second ?: return null
        // 实测（2026-12-16 单变量）：这条接口的 a_bogus 与 sec_user_id 绑定，对不上时服务端回
        // **200 + 0 字节**（不是 4xx、也不是总错）。所以空响应不是「没数据」，是「签名不是这个人」，
        // 必须重截一条 —— 之前把 0 字节当成功，主页就一直是空白。
        if (body.length < 300) {
            YLog.w("douyin", "主页签名与 sec_user_id 不匹配（${body.length} 字节），重截一条")
            profileUrls.remove(secUid)
            body = signed(profileUrls, secUid, "https://www.douyin.com/user/$secUid",
                listOf("user/profile/other"))?.second ?: return null
            if (body.length < 300) {
                YLog.w("douyin", "主页重截后仍是 ${body.length} 字节，这条不放数据")
                return null
            }
        }
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val u = root["user"]?.jsonObject ?: return null
        val name = u["nickname"]?.jsonPrimitive?.contentOrNull ?: return null
        val follower = u["mplatform_followers_count"]?.jsonPrimitive?.longOrNull
            ?: u["follower_count"]?.jsonPrimitive?.longOrNull ?: 0L
        val following = u["following_count"]?.jsonPrimitive?.longOrNull ?: 0L
        val sign = u["signature"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val face = u["avatar_300x300"]?.jsonObject?.get("url_list")?.jsonArray
            ?.firstOrNull()?.jsonPrimitive?.contentOrNull
        YLog.i("douyin", "主页 $name 粉丝=$follower 作品数=${u["aweme_count"]?.jsonPrimitive?.intOrNull}")
        return SpaceUser(
            mid = 0L,
            name = name,
            face = face,
            sign = sign,
            follower = follower,
            following = following,
        )
    }

    /** 一页投稿：条目 + 下一页游标 + 还有没有 */
    data class DouyinPage(val items: List<MvItem>, val nextCursor: Long, val hasMore: Boolean)

    /**
     * 用户投稿（`aweme/post`）。这条接口的 a_bogus 绑整条 query，换 `max_cursor` 一个字就 403，
     * 所以第 2 页起只能让作者页自己滚出来再截（见 `DouyinWeb.collectPosts`）。
     * 第一页 URL 池里有就直接复放，没有才开页面；第二页不给开页面 —— 由这里显式调收集器，
     * 免得一次翻页开两次窗。
     */
    suspend fun posts(secUid: String, cursor: Long = 0L): DouyinPage? {
        var body = postPage(secUid, cursor)
        if (body == null && cursor != 0L) {
            val got = DouyinWeb.collectPosts(secUid) ?: 0
            if (got > 0) body = postPage(secUid, cursor)
        }
        if (body == null) return null
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val arr = root["aweme_list"]?.jsonArray ?: return null
        val out = arr.mapNotNull { mapAweme(it, secUid) }
        // has_more 抖音回的是 1/0，也见过 true/false，两种都认
        val hasMore = runCatching {
            root["has_more"]?.jsonPrimitive?.let { if (it.isString) it.content == "1" else it.intOrNull == 1 }
        }.getOrNull() ?: false
        val next = root["max_cursor"]?.jsonPrimitive?.longOrNull ?: 0L
        YLog.i("douyin", "投稿 $secUid(cursor=$cursor) -> ${out.size} 条，has_more=$hasMore next=$next")
        return DouyinPage(out, next, hasMore)
    }

    /** 取某一页的响应体：先看池子，池子没有才走「首屏截一条」那条老路（只对 cursor=0 有效） */
    private suspend fun postPage(secUid: String, cursor: Long): String? {
        DouyinWeb.pooled("post:$secUid:$cursor")?.let { s ->
            replay(s.url, s.method)?.let { return it }
        }
        if (cursor != 0L) return null
        return signed(postUrls, "$secUid:0", "https://www.douyin.com/user/$secUid",
            listOf("aweme/post"))?.second
    }

    /**
     * 一条 aweme JSON → MvItem。投稿、搜索共用同一份字段口径，
     * 免得两处各写一遍、以后一边改了另一边忘。
     * 播放量只读 play_count：读不到就当 0，不拿 digg_count 冒充。
     */
    private fun mapAweme(el: JsonElement, fallbackSecUid: String?): MvItem? {
        val o = el as? JsonObject ?: return null
        val id = o["aweme_id"]?.jsonPrimitive?.contentOrNull ?: return null
        val desc = o["desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val dur = o["duration"]?.jsonPrimitive?.longOrNull ?: 0L
        val video = o["video"] as? JsonObject
        val cover = video?.get("cover")?.jsonObject?.get("url_list")?.jsonArray
            ?.firstOrNull()?.jsonPrimitive?.contentOrNull
            ?: video?.get("origin_cover")?.jsonObject?.get("url_list")?.jsonArray
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull
        val playCount = (o["statistics"] as? JsonObject)
            ?.get("play_count")?.jsonPrimitive?.longOrNull ?: 0L
        val play = (video?.get("play_addr_h264") as? JsonObject)?.get("url_list")?.jsonArray
            ?.firstOrNull()?.jsonPrimitive?.contentOrNull
            ?: (video?.get("play_addr") as? JsonObject)?.get("url_list")?.jsonArray
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull
        val author = o["author"] as? JsonObject
        return MvItem(
            id = id,
            title = desc.trim().ifBlank { "抖音视频" },
            author = author?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty(),
            coverUrl = cover,
            durationMs = dur,
            playCount = playCount,
            sourceId = DouyinSource.ID,
            authorSecUid = author?.get("sec_uid")?.jsonPrimitive?.contentOrNull
                ?: fallbackSecUid.orEmpty(),
            directUrl = play,
        )
    }

    /**
     * 抖音搜索（视频）。**签名不可复用**：搜索的 a_bogus 跟 keyword 绑死，换一个词就废。
     *
     * 2026-12-30 实测：`/search/` 下的任何路径一律撞验证码（8542 字节中间页、可见文字 4 字），
     * 所以改走「借页面现签」——在 `www.douyin.com/jingxuan` 里用页面自己的 XHR 发
     * `/aweme/v1/web/general/search/single/`，由 sdk-glue 现补 a_bogus / msToken。
     * 宿主实测：200、960,820 字节、`status_code:0`、真实视频条目。
     *
     * 抽取在页面侧做（`__dxExtractVideo`），只回界面画得出来的字段。
     */
    suspend fun searchVideos(keyword: String, page: Int = 1, size: Int = 12): List<MvItem> {
        if (keyword.isBlank()) return emptyList()
        val offset = ((page - 1).coerceAtLeast(0)) * size
        val req = "https://www.douyin.com/aweme/v1/web/general/search/single/?" +
            "device_platform=webapp&aid=6383&channel=channel_pc_web" +
            "&search_channel=aweme_general&keyword=" + Uri.encode(keyword) +
            "&search_source=normal_search&query_correct_type=1&is_filter_search=0" +
            "&offset=$offset&count=$size" +
            "&pc_client_type=1&version_code=170400&version_name=17.4.0&cookie_enabled=true" +
            "&platform=PC&browser_language=zh-CN&browser_platform=Win32&browser_name=Chrome" +
            "&browser_version=138.0.0.0&browser_online=true"
        val raw = DyXhr.fetch(
            pageUrl = "https://www.douyin.com/jingxuan",
            reqUrl = req,
            host = "www.douyin.com",
            video = true,
        ) ?: return emptyList()
        val arr = runCatching { AppJson.parseToJsonElement(raw).jsonArray }.getOrNull()
        if (arr == null) {
            YLog.w("douyin", "搜索「$keyword」页面侧没回数组：${raw.take(160)}")
            return emptyList()
        }
        val out = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["aweme_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            MvItem(
                id = id,
                title = o["desc"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { "抖音视频" }
                    ?: "抖音视频",
                author = o["nickname"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                durationMs = o["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
                playCount = o["play_count"]?.jsonPrimitive?.longOrNull ?: 0L,
                sourceId = DouyinSource.ID,
                authorSecUid = o["sec_uid"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                directUrl = o["play"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
            )
        }
        YLog.i("douyin", "搜索「$keyword」p$page -> ${out.size} 条（数组 ${arr.size} 项）")
        return out.take(size)
    }

    // ---- 内部 ----

    /**
     * 一处签名 URL 的取法：缓存新鲜就直接复放；否则开页面截一条 ——
     * 截取时会顺带把那条请求的响应体复放回来，所以首屏这次不用再多请求一遍。
     */
    private suspend fun signed(
        cache: ConcurrentHashMap<String, Signed>,
        key: String,
        pageUrl: String,
        matches: List<String>,
        clickJs: String? = null,
        /** 桌面 UA 冷页面（评论/回复），复放也必须用同一个 UA，否则同一份签名换 UA 就 0 字节 */
        desktop: Boolean = false,
    ): Triple<String, String, String>? {
        val ua = if (desktop) HiddenShell.UA_DESKTOP_LINUX else Http.UA
        val hit = cache[key]
        if (hit != null && System.currentTimeMillis() - hit.at < URL_TTL_MS) {
            replay(hit.url, hit.method, ua = ua)?.let { return Triple(hit.url, it, hit.method) }
            cache.remove(key)
            YLog.i("douyin", "签名 URL 过期或失效，重新截一条（$key）")
        }
        val got = DouyinWeb.signed(pageUrl, matches, clickJs = clickJs, desktop = desktop) ?: return null
        cache[key] = Signed(got.first, got.third, System.currentTimeMillis())
        return got
    }

    /**
     * 评论签名（全局一份）。命中就直接复放，不命中才开一次视频页截。
     * 这一份同时被 feed 借用（[com.yanchi.music.data.source.douyin.DouyinWeb.feedJson] 走签名池）。
     */
    private suspend fun signedComment(awemeId: String): Triple<String, String, String>? {
        // 先问全站签名池：DyPage 每次截到 URL 都会往里放一份，预热（warm）走的也是这个池。
        // 以前评论只认自己这个 private var，池里明明有一条现成的也用不上 —— 预热等于白做。
        DySignPool.get("comment/list")?.let { pooled ->
            replay(pooled.url, pooled.method)?.let {
                YLog.i("douyin", "评论用池里的签名（${(System.currentTimeMillis() - pooled.at) / 1000}s 前截的，没开页面）")
                return Triple(pooled.url, it, pooled.method)
            }
        }
        val hit = commentSign
        if (hit != null && System.currentTimeMillis() - hit.at < URL_TTL_MS) {
            replay(hit.url, hit.method)?.let {
                YLog.i("douyin", "评论复用全局签名（${(System.currentTimeMillis() - hit.at) / 1000}s 前截的，没开页面）")
                return Triple(hit.url, it, hit.method)
            }
            commentSign = null
            YLog.i("douyin", "评论全局签名失效，重新截一条")
        }
        // 借签**提到开页面之前**：借签是一次 HTTP（几百毫秒），开页面是十几秒。
        // 2026-12-28 18:36 的真机日志里，评论区点开就是「开页面 → 15.4 秒 0 请求 → 销毁 →
        // 再开一次冷路径」——用户看到的是转圈三十秒。既然评论的 a_bogus 可以借，
        // 就该先花几百毫秒试一次，试不成再去开页面。
        if (System.currentTimeMillis() >= borrowColdUntil) {
            borrowComment(awemeId, 0L, 5)?.let { (url, body) ->
                YLog.i("douyin", "评论借签成功（没开页面，用池里别的签名重拼的）")
                commentSign = Signed(url, "GET", System.currentTimeMillis())
                DySignPool.put("comment/list", url, "GET")
                return Triple(url, body, "GET")
            }
        } else {
            YLog.i("douyin", "借签在冷却中（还剩 ${(borrowColdUntil - System.currentTimeMillis()) / 1000}s），直接开页面")
        }

        val got = DouyinWeb.signed(
            "https://www.douyin.com/video/$awemeId",
            listOf("comment/list"),
            clickJs = CLICK_COMMENT_JS,
        )
        if (got != null) {
            commentSign = Signed(got.first, got.third, System.currentTimeMillis())
            return got
        }

        YLog.w("douyin", "评论这次彻底没拿到（没开第二轮页面；池里：${DySignPool.keys()}）")
        return null
    }

    /**
     * 借签失败的冷却：借签不成立时（抖音不认这条签名），每条评论都白花一次 HTTP。
     * 冷却 10 分钟内不再试，直接去开页面 —— 反正开页面是唯一剩下的路。
     */
    @Volatile
    private var borrowColdUntil: Long = 0L

    /**
     * 借一条池里的签名（任意接口）重拼成 `comment/list`。
     *
     * 只换 path 和 `aweme_id` / `cursor` / `count`，其余 query 原样带走 —— 那些参数
     * （device_platform、aid、channel、version_code、webid、uifid、verifyFp…）本来就是
     * 页面自己发请求时带的，不是我拼的。返回体必须 `status_code=0` 且够长才算数。
     */
    private suspend fun borrowComment(awemeId: String, cursor: Long, count: Int): Pair<String, String>? {
        val (key, sign) = DySignPool.anySign() ?: return null
        val base = runCatching { java.net.URI(sign.url) }.getOrNull() ?: return null
        val query = base.rawQuery ?: return null
        if (!query.contains("a_bogus=")) return null
        val kept = query.split("&").filter { p ->
            val k = p.substringBefore('=')
            k.isNotEmpty() && k != "aweme_id" && k != "cursor" && k != "count" &&
                k != "max_cursor" && k != "comment_id"
        }
        val rebuilt = buildString {
            append("https://").append(base.host).append("/aweme/v1/web/comment/list/?")
            append(kept.joinToString("&"))
            append("&aweme_id=").append(awemeId)
            append("&cursor=").append(cursor)
            append("&count=").append(count)
            append("&item_type=0")
        }
        YLog.i("douyin", "借签重拼：来源池 key=$key，path=${base.rawPath}")
        // 复放本身失败（网络/超时）：不冷却，这是偶发，下次还该试
        val body = replay(rebuilt, "GET") ?: return null
        if (body.length < 300) {
            YLog.w("douyin", "借签复放 ${body.length} 字节（太短，不算）")
            // 200 但空/太短 = 抖音这条签名不认这个接口，值得冷静一会儿，别每条评论都白花一次 HTTP
            borrowColdUntil = System.currentTimeMillis() + 10 * 60 * 1000L
            return null
        }
        val code = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["status_code"]?.jsonPrimitive?.intOrNull
        }.getOrNull() ?: -1
        if (code != 0) {
            YLog.w("douyin", "借签复放 status_code=$code（这条签名对 comment/list 不认），借签冷却 10 分钟")
            borrowColdUntil = System.currentTimeMillis() + 10 * 60 * 1000L
            return null
        }
        return rebuilt to body
    }

    /**
     * 评论：签名 URL 当基底，`cursor`/`count` 直接改 —— 实测 a_bogus 没把这两个算进去
     * （原样 cursor=0&count=5 与改成 cursor=5&count=20 都 status_code=0，后者首条正好是第 6 条）。
     */
    private suspend fun commentBody(awemeId: String, cursor: Long, count: Int): String? {
        val (url, firstBody, method) = signedComment(awemeId) ?: return null
        if (cursor == 0L && count == 5) return firstBody
        val changed = url
            .replace(Regex("cursor=\\d+"), "cursor=$cursor")
            .replace(Regex("count=\\d+"), "count=$count")
        if (changed == url) return firstBody
        val body = replay(changed, method) ?: return if (cursor == 0L) firstBody else null
        val code = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["status_code"]?.jsonPrimitive?.intOrNull
        }.getOrNull() ?: -1
        if (code != 0) {
            YLog.w("douyin", "评论复放 status_code=$code，全局签名作废")
            commentSign = null
            return if (cursor == 0L) firstBody else null
        }
        return body
    }

    /**
     * 回复列表的签名 URL：**只能**截页面自己发的那条。
     *
     * 以前这里先试「拿 comment/list 的签名，把 path 改成 `comment/list/reply/` + 补 comment_id 复放」，
     * 2026-12-28 宿主机同引擎实测结果是 **200 + 0 字节**（软拒，和主页那条一样）—— 派生不通，
     * 留着只是每次白花一次请求、还把「没数据」误判成「没签名」。已删除。
     *
     * 页面必须用 **Linux 桌面 UA** 打开：移动 UA 下 `www.douyin.com/video/{id}` 会 302 到
     * `m.douyin.com/share/video/{id}`，那页是纯 SSR 分享页，一条 `/aweme/v1/` 都不发
     * （实测 30 秒 0 条），请求 30 秒也截不到东西。
     */
    private suspend fun replyBody(awemeId: String, commentId: String, cursor: Long, count: Int): String? {
        val key = "$awemeId:$commentId"
        val hit = replyUrls[key]
        if (hit != null && System.currentTimeMillis() - hit.at < URL_TTL_MS) {
            val body = replay(hit.url, hit.method, ua = HiddenShell.UA_DESKTOP_LINUX)
            if (body != null && statusOf(body) == 0) return body
            replyUrls.remove(key)
            YLog.i("douyin", "回复签名 URL 过期或失效，重新取（$key）")
        }
        val got = signed(
            replyUrls, key, "https://www.douyin.com/video/$awemeId",
            listOf("comment/list/reply", "comment/reply"),
            clickJs = CLICK_REPLY,
            desktop = true,
        )
        if (got == null) YLog.w("douyin", "回复现签这轮没截到（$key）")
        return got?.second
    }

    private fun statusOf(body: String): Int = runCatching {
        AppJson.parseToJsonElement(body).jsonObject["status_code"]?.jsonPrimitive?.intOrNull
    }.getOrNull() ?: -1

    /** 原生复放：GET 原样、POST 补 form 头 + 空 body。短于 300 字节算失败，不把风控包当数据 */
    private suspend fun replay(
        url: String,
        method: String = "GET",
        ua: String = Http.UA,
    ): String? = DouyinWeb.replay(url, method, ua = ua)?.takeIf { it.length > 300 }

    private fun parseComments(root: JsonObject): List<VideoComment> {
        val arr = root["comments"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val cid = o["cid"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val text = o["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (text.isBlank()) return@mapNotNull null
            val user = o["user"]?.jsonObject
            VideoComment(
                id = cid,
                user = user?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "抖音用户" },
                avatar = user?.get("avatar_thumb")?.jsonObject?.get("url_list")?.jsonArray
                    ?.firstOrNull()?.jsonPrimitive?.contentOrNull,
                text = text,
                likes = o["digg_count"]?.jsonPrimitive?.intOrNull ?: 0,
                timeSec = o["create_time"]?.jsonPrimitive?.longOrNull ?: 0L,
                platform = "douyin",
                userSecUid = user?.get("sec_uid")?.jsonPrimitive?.contentOrNull.orEmpty(),
                replyCount = o["reply_comment_total"]?.jsonPrimitive?.intOrNull ?: 0,
                rootId = cid,
            )
        }
    }

}
