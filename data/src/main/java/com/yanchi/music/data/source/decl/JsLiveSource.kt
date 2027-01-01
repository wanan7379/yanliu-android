package com.yanchi.music.data.source.decl

import com.yanchi.music.core.bridge.JsRunner
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LiveSecond
import com.yanchi.music.data.model.LiveSort
import com.yanchi.music.data.source.LiveSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 「脚本直播源」：列表能力写成 JS，在站点页面里跑，返回 JSON。
 *
 * 和 [DeclarativeLiveSource] 的分工，判据在《砚听-声明式源》§27.8：
 * 配置只能做「一条响应 → 一层行 → 按路径取字段」，而斗鱼/B 站这几家要的是
 * 「一页拆两级」「`cate2Id` 换 `shortName`」「`187.3万` 换数字」「剥 `<em>` 标签」、
 * 甚至跨 host 取数（不吃 CORS 走 `__vgFetch`）。这些正是脚本擅长、配置永远表达不了的。
 *
 * ## 脚本约定
 *
 * `VG` 上挂四个函数，参数是普通对象，返回值一律可 JSON 化：
 *
 * ```js
 * var VG = {
 *   // {page,size} → [{id,uid,title,anchor,avatar,cover,online,second,area,liveStatus}]
 *   async liveRecommend(a) {},
 *   // {keyword,page,size} → 同上
 *   async liveSearch(a) {},
 *   // {} → [{id,name,parentId,group}]，parentId 空 = 一级
 *   async liveAreas(a) {},
 *   // {parentId,areaId,page,size,sort} → 房间数组
 *   async liveAreaRooms(a) {}
 * }
 * ```
 *
 * **没实现的那一层直接不写**：Kotlin 侧拿到 null / 脚本报错就转给同 id 手写源 [base]，
 * 不会把「脚本没写」变成「这个源不支持」。
 *
 * 取流 / 弹幕 / 关注 / 批量状态一律转 [base]（和 [DeclarativeLiveSource] 同一条规矩）。
 */
class JsLiveSource(
    override val id: String,
    override val liveName: String,
    private val pageUrl: String,
    private val script: String,
    private val cookieHost: String? = null,
    private val timeoutMs: Long = 30_000,
    override val searchable: Boolean = false,
    override val hasAreas: Boolean = false,
    override val areaSorts: List<String> = emptyList(),
    private val secondKind: LiveSecond = LiveSecond.NONE,
    private val base: LiveSource? = null,
    /** 打桩点：单测里换成假 runner，不碰 WebView */
    private val runner: suspend (fn: String, arg: JsonObject) -> String? = { fn, arg ->
        JsRunner.run(
            pageUrl = pageUrl,
            script = script,
            call = "VG.$fn($arg)",
            cookieHost = cookieHost,
            mobileUa = false,
            timeoutMs = timeoutMs,
        )
    },
) : LiveSource {

    private val log: String get() = "js-live/$id"

    override val nativePlay: Boolean get() = base?.nativePlay ?: false

    override fun webUrl(roomId: String): String = base?.webUrl(roomId).orEmpty()

    // ---------------- 与脚本的桥 ----------------

    /** 调一层脚本；null = 这一层没实现或脚本报错，调用方据此转给 base */
    private suspend fun call(fn: String, arg: JsonObject): String? {
        val text = runCatching { runner(fn, arg) }.getOrElse { e ->
            YLog.w(log, "$id $fn 调用失败：${e.javaClass.simpleName} ${e.message}")
            return null
        } ?: return null
        if (text.startsWith("{\"__error\"")) {
            YLog.w(log, "$id $fn 脚本报错：${text.take(200)}")
            return null
        }
        return text
    }

    private suspend fun roomsOf(
        fn: String,
        arg: JsonObject,
        fallback: suspend () -> List<LiveRoom>,
    ): List<LiveRoom> {
        val text = call(fn, arg) ?: return fallback()
        val arr = runCatching { AppJson.parseToJsonElement(text).let { it as JsonArray } }.getOrElse {
            YLog.w(log, "$id $fn 返回的不是数组：${text.take(120)}")
            return fallback()
        }
        return arr.mapNotNull { (it as? JsonObject)?.let(::roomOf) }
    }

    /** 一条脚本房间 → [LiveRoom]。`id` 空的丢；标题与封面都空的也丢（画出来是块空白） */
    internal fun roomOf(o: JsonObject): LiveRoom? {
        val rid = o["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val cover = o["cover"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (title.isBlank() && cover.isBlank()) return null
        return LiveRoom(
            id = rid,
            uid = o["uid"]?.jsonPrimitive?.longOrNull ?: 0L,
            title = title,
            anchor = o["anchor"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            avatar = o["avatar"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cover = cover,
            online = o["online"]?.jsonPrimitive?.longOrNull ?: 0L,
            second = o["second"]?.jsonPrimitive?.longOrNull ?: 0L,
            secondKind = secondKind,
            area = o["area"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            sourceId = id,
            liveStatus = o["liveStatus"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }

    // ---------------- LiveSource ----------------

    override suspend fun recommend(page: Int, size: Int): List<LiveRoom> {
        val arg = buildJsonObject {
            put("page", page)
            put("size", size)
        }
        val got = roomsOf("liveRecommend", arg) { base?.recommend(page, size).orEmpty() }
        YLog.i(log, "$id 推荐 p=${page + 1} -> ${got.size} 个直播间（脚本）")
        return got
    }

    override suspend fun search(keyword: String, page: Int, size: Int): List<LiveRoom> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList()
        val arg = buildJsonObject {
            put("keyword", kw)
            put("page", page)
            put("size", size)
        }
        val got = roomsOf("liveSearch", arg) { base?.search(kw, page, size).orEmpty() }
        YLog.i(log, "$id 搜「$kw」p=${page + 1} -> ${got.size} 个直播间（脚本）")
        return got
    }

    override suspend fun areas(): List<LiveArea> {
        val text = call("liveAreas", buildJsonObject { }) ?: return base?.areas().orEmpty()
        val arr = runCatching { AppJson.parseToJsonElement(text) as JsonArray }.getOrElse {
            YLog.w(log, "$id liveAreas 返回的不是数组：${text.take(120)}")
            return base?.areas().orEmpty()
        }
        val out = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val aid = o["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            LiveArea(
                id = aid,
                name = name,
                parentId = o["parentId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                group = o["group"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                sourceId = id,
            )
        }
        YLog.i(log, "$id 分区 ${out.size} 个（脚本）")
        return out
    }

    override suspend fun areaRooms(
        parentId: String,
        areaId: String,
        page: Int,
        size: Int,
        sort: String,
    ): List<LiveRoom> {
        val arg = buildJsonObject {
            put("parentId", parentId)
            put("areaId", areaId)
            put("page", page)
            put("size", size)
            put("sort", sort.ifBlank { LiveSort.HOT })
        }
        val got = roomsOf("liveAreaRooms", arg) {
            base?.areaRooms(parentId, areaId, page, size, sort).orEmpty()
        }
        YLog.i(log, "$id 分区 $parentId/$areaId p=${page + 1} -> ${got.size} 个直播间（脚本）")
        return got
    }

    // ---------------- 转给同 id 手写源 ----------------

    override suspend fun play(roomId: String, quality: String) = base?.play(roomId, quality)

    override fun danmakuFlow(roomId: String) = base?.danmakuFlow(roomId)

    override val danmakuSendable: Boolean get() = base?.danmakuSendable ?: false

    override val danmakuMaxLen: Int get() = base?.danmakuMaxLen ?: 100

    override suspend fun sendDanmaku(roomId: String, text: String) =
        base?.sendDanmaku(roomId, text) ?: com.yanchi.music.data.model.DanmakuSendResult.Unsupported

    override suspend fun emoticons(roomId: String) = base?.emoticons(roomId).orEmpty()

    override suspend fun followed() = base?.followed().orEmpty()

    override suspend fun setFollow(roomId: String, on: Boolean) = base?.setFollow(roomId, on) ?: false

    override suspend fun state(roomId: String) = base?.state(roomId)

    override suspend fun isLive(roomId: String) = base?.isLive(roomId)

    override suspend fun states(roomIds: List<String>) = base?.states(roomIds).orEmpty()
}
