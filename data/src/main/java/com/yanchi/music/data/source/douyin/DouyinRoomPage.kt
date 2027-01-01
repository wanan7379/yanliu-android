package com.yanchi.music.data.source.douyin

import com.yanchi.music.core.json.AppJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * 抖音**房间页 SSR** 里的房间数据。
 *
 * ## 为什么需要这一条
 * `webcast/room/web/enter/` 这条接口在 2027-01-01 的复测里**带真登录 Cookie 也回 200 空字节**
 * （导出 App 内 WebView 的 68 个 douyin cookie，UA 换成与 Cookie 一致的 Windows / Mac Chrome 都试过），
 * 房间换三个、加不加 `is_need_double_stream` 都一样。也就是说进房接口现在要 `a_bogus`/`msToken`，
 * 纯 HTTP 拼参数这条路已经不通 —— 再把它当唯一通路，取流、状态、弹幕会一起挂。
 *
 * 同一时刻 `GET live.douyin.com/<web_rid>`（**不带任何 Cookie**）回的页面里
 * `"roomStore":{"roomInfo":{"room":{…}}}` 是**和进房接口同构的整份房间对象**：
 * `id_str` / `status` / `title` / `owner` / `cover` / `room_view_stats` / `stream_url`（hls+flv 两套 map）都在。
 * 所以 [DouyinLiveSource] 改成「先试接口、空了读页面」，解析器完全复用。
 *
 * ## 页面的两种编码
 * - 未登录：整页 1.1 MB，JSON 被转义成 `\"roomStore\":{\"roomInfo\":…`；
 * - 带登录 Cookie：87 KB，`"roomStore":{"roomInfo":…` 直接是明文。
 * 两种都先做一次 `\"` → `"` 的局部反转义再找锚点，免得写两份解析。
 *
 * 页面里 `roomStore` 会出现两次（前一次 `roomInfo` 是空对象），所以**取第一个 `room` 非空的**。
 */
internal object DouyinRoomPage {

    /** `"roomStore":{"roomInfo":{"room":` 之后的那个 `{` 才是房间对象 */
    private const val ANCHOR = "\"roomStore\":{\"roomInfo\":{\"room\":"

    /** 房间对象可能很大（含两套码流的完整地址），匹配时给个上限防止坏页面把内存吃穿 */
    private const val MAX_ROOM = 400_000

    /**
     * 从房间页 HTML 里取房间对象。取不到回 null —— 调用方照旧走「这间房没拿到」的分支，
     * 不拿空对象冒充成功。
     */
    fun roomOf(html: String): JsonObject? {
        if (html.isBlank()) return null
        val text = html.replace("\\\"", "\"")
        var from = 0
        while (true) {
            val at = text.indexOf(ANCHOR, from)
            if (at < 0) return null
            val start = at + ANCHOR.length
            val json = braceBlock(text, start)
            if (json != null) {
                val obj = runCatching { AppJson.parseToJsonElement(json) as? JsonObject }.getOrNull()
                // 空壳（`{}` 或没有 id_str 的那份）继续找下一处
                val id = obj?.get("id_str")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (obj != null && id.isNotBlank()) return obj
            }
            from = start
        }
    }

    /**
     * 从 [start]（指向 `{`）起做括号配对，返回这一整段对象文本。
     * 字符串里的 `{}` 和 `\"` 都要跳过，否则房间标题里有一个花括号就把 JSON 切坏。
     */
    internal fun braceBlock(text: String, start: Int): String? {
        if (start >= text.length || text[start] != '{') return null
        var depth = 0
        var inStr = false
        var i = start
        val limit = minOf(text.length, start + MAX_ROOM)
        while (i < limit) {
            val c = text[i]
            if (inStr) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return text.substring(start, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }
}
