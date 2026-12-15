package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.bridge.HiddenWeb
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.CommentPage
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.SpaceUser
import com.yanchi.music.data.model.VideoComment
import kotlinx.serialization.json.JsonArray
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

    private const val URL_TTL_MS = 20 * 60 * 1000L

    /**
     * 评论页不会自己弹评论：得点一下那个评论图标（宿主机实测页面有时 12~20s 才自己发，
     * 有时一直不发）。这里挂一个自循环点击，覆盖二十来秒，点不到也不算失败 ——
     * 只要页面自己发了同样能截到。
     */
    private const val CLICK_COMMENT =
        "(function(){var n=0;var t=setInterval(function(){n++;var b=document.querySelector('[data-e2e=\"feed-comment-icon\"]')" +
            "||document.querySelector('[data-e2e=\"comment-icon\"]')" +
            "||document.querySelector('[data-e2e=\"video-comment-icon\"]');" +
            "if(b&&n<9){try{b.click()}catch(e){}}if(n>12)clearInterval(t);},1500);return 'arming'})()"

    /** 页面里的「展开 N 条回复」：点开它页面才会去发 comment/list/reply */
    private const val CLICK_REPLY =
        "(function(){var n=0;var t=setInterval(function(){n++;" +
            "var b=document.querySelector('[data-e2e=\"comment-reply-expand\"]')" +
            "||document.querySelector('[data-e2e=\"comment-reply\"]')" +
            "||document.querySelector('.reply-expand');" +
            "if(b&&n<6){try{b.click()}catch(e){}}if(n>10)clearInterval(t);},1200);return 'arming'})()"

    private class Signed(val url: String, val at: Long)

    private val commentUrls = ConcurrentHashMap<String, Signed>()
    /** 回复列表的签名 URL 缓存（键 = awemeId:commentId） */
    private val replyUrls = ConcurrentHashMap<String, Signed>()
    private val postUrls = ConcurrentHashMap<String, Signed>()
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
        val body = signed(profileUrls, secUid, "https://www.douyin.com/user/$secUid",
            listOf("user/profile/other"))?.second ?: return null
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

    /** 用户投稿列表（`aweme/post`）：返回 (作品 JSON 里能直接用的几样, has_more) */
    suspend fun posts(secUid: String): List<MvItem>? {
        val body = signed(postUrls, secUid, "https://www.douyin.com/user/$secUid",
            listOf("aweme/post"))?.second ?: return null
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val arr = root["aweme_list"]?.jsonArray ?: return null
        val out = arr.mapNotNull { el ->
            val o = el.jsonObject
            val id = o["aweme_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val desc = o["desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val dur = o["duration"]?.jsonPrimitive?.longOrNull ?: 0L
            val cover = o["video"]?.jsonObject?.get("cover")?.jsonObject?.get("url_list")?.jsonArray
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull
                ?: o["video"]?.jsonObject?.get("origin_cover")?.jsonObject?.get("url_list")?.jsonArray
                    ?.firstOrNull()?.jsonPrimitive?.contentOrNull
            // 播放量只读 play_count。0.18.12 之前这里拿 digg_count 冒充播放量，
            // 界面上「X 播放」其实是点赞数 —— 那是编数字，改成读不到就不显示。
            val statJson = o["statistics"] as? JsonObject
            val playCount = statJson?.get("play_count")?.jsonPrimitive?.longOrNull ?: 0L
            val play = ((o["video"]?.jsonObject?.get("play_addr_h264") as? JsonObject)?.get("url_list") as? JsonArray)
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull
                ?: ((o["video"]?.jsonObject?.get("play_addr") as? JsonObject)?.get("url_list") as? JsonArray)
                    ?.firstOrNull()?.jsonPrimitive?.contentOrNull
            MvItem(
                id = id,
                title = desc.trim().ifBlank { "抖音视频" },
                author = o["author"]?.jsonObject?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = cover,
                durationMs = dur,
                playCount = playCount,
                sourceId = "douyin",
                authorSecUid = secUid,
                directUrl = play,
            )
        }
        YLog.i("douyin", "投稿 $secUid -> ${out.size} 条（has_more=${root["has_more"]?.jsonPrimitive?.intOrNull}）")
        return out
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
    ): Pair<String, String>? {
        val hit = cache[key]
        if (hit != null && System.currentTimeMillis() - hit.at < URL_TTL_MS) {
            replay(hit.url)?.let { return hit.url to it }
            cache.remove(key)
            YLog.i("douyin", "签名 URL 过期或失效，重新截一条（$key）")
        }
        val got = HiddenWeb.douyinSigned(pageUrl, matches, clickJs = clickJs, mobileUa = false) ?: return null
        cache[key] = Signed(got.first, System.currentTimeMillis())
        return got
    }

    /**
     * 评论：签名 URL 当基底，`cursor`/`count` 直接改 —— 实测 a_bogus 没把这两个算进去
     * （原样 cursor=0&count=5 与改成 cursor=5&count=20 都 status_code=0，后者首条正好是第 6 条）。
     */
    private suspend fun commentBody(awemeId: String, cursor: Long, count: Int): String? {
        val (url, firstBody) = signed(
            commentUrls, awemeId, "https://www.douyin.com/video/$awemeId", listOf("comment/list"),
            clickJs = CLICK_COMMENT,
        ) ?: return null
        if (cursor == 0L && count == 5) return firstBody
        val changed = url
            .replace(Regex("cursor=\\d+"), "cursor=$cursor")
            .replace(Regex("count=\\d+"), "count=$count")
        if (changed == url) return firstBody
        val body = replay(changed) ?: return if (cursor == 0L) firstBody else null
        val code = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["status_code"]?.jsonPrimitive?.intOrNull
        }.getOrNull() ?: -1
        if (code != 0) {
            YLog.w("douyin", "评论复放 status_code=$code，签名 URL 作废")
            commentUrls.remove(awemeId)
            return if (cursor == 0L) firstBody else null
        }
        return body
    }

    /**
     * 回复：先缓存，再「comment/list 派生」，最后「开页面截 comment/list/reply」。
     * 派生那步必带 status_code 检查，非 0 就当没成，不把错误包当数据。
     */
    private suspend fun replyBody(awemeId: String, commentId: String, cursor: Long, count: Int): String? {
        val key = "$awemeId:$commentId"
        val hit = replyUrls[key]
        if (hit != null && System.currentTimeMillis() - hit.at < URL_TTL_MS) {
            val body = replay(hit.url)
            if (body != null && statusOf(body) == 0) return body
            replyUrls.remove(key)
            YLog.i("douyin", "回复签名 URL 过期或失效，重新取（$key）")
        }
        val derived = deriveReplyUrl(awemeId, commentId, cursor, count)
        if (derived != null) {
            replyUrls[key] = Signed(derived, System.currentTimeMillis())
            return replay(derived)
        }
        val got = signed(
            replyUrls, key, "https://www.douyin.com/video/$awemeId",
            listOf("comment/list/reply", "comment/reply"),
            clickJs = CLICK_REPLY,
        )
        return got?.second
    }

    /** 从 comment/list 的签名 URL 派生 reply URL；派生后先探一次，非 0 返回 null */
    private suspend fun deriveReplyUrl(awemeId: String, commentId: String, cursor: Long, count: Int): String? {
        val (base, _) = signed(
            commentUrls, awemeId, "https://www.douyin.com/video/$awemeId", listOf("comment/list"),
            clickJs = CLICK_COMMENT,
        ) ?: return null
        if (!base.contains("comment/list")) return null
        var derived = base.replaceFirst("/comment/list/", "/comment/list/reply/")
        if (derived == base) return null
        derived = if (derived.contains("comment_id=")) {
            derived.replace(Regex("comment_id=[0-9]+"), "comment_id=$commentId")
        } else {
            "$derived&comment_id=$commentId"
        }
        derived = derived
            .replace(Regex("cursor=[0-9]+"), "cursor=$cursor")
            .replace(Regex("count=[0-9]+"), "count=$count")
        val probe = replay(derived) ?: return null
        val code = statusOf(probe)
        if (code != 0) {
            YLog.w("douyin", "派生 reply URL 复放 status_code=$code（路径改写不放行，改走页面截取）")
            return null
        }
        return derived
    }

    private fun statusOf(body: String): Int = runCatching {
        AppJson.parseToJsonElement(body).jsonObject["status_code"]?.jsonPrimitive?.intOrNull
    }.getOrNull() ?: -1

    private suspend fun replay(url: String): String? = runCatching {
        Http.call(
            url,
            headers = mapOf(
                "User-Agent" to Http.UA,
                "Referer" to "https://www.douyin.com/",
                "Accept" to "application/json, text/plain, */*",
            ),
            raw = true,
        ) { resp -> if (resp.isSuccessful) resp.body.string() else null }
    }.getOrNull()?.takeIf { it.length > 300 }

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
