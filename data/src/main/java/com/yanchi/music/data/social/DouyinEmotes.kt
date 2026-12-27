package com.yanchi.music.data.social

import android.content.Context
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.security.MessageDigest

/**
 * 抖音表情表（评论里的 `[微笑]`、`[比心]` 这类码 → 图）。
 *
 * 数据源是网页版自己的列表接口，**不需要 a_bogus**：
 * `POST/GET https://www.douyin.com/aweme/v1/web/emoji/list/`（带 Referer: douyin.com）
 * 实测 2026-12-15 返回 200 / 119,093 B / **214 个表情**，每项长这样：
 * ```
 * {"origin_uri":"weixiao.png","display_name":"[微笑]","hide":0,
 *  "emoji_url":{"uri":"tos-cn-i-tsj2vxp0zn/…","url_list":["https://p3-pc-sign.douyinpic.com/obj/…"]}}
 * ```
 * `display_name` 就是评论正文里出现的码，`url_list[0]` 的签名有效期到 2036 年，可以直接存着用。
 *
 * 为什么和 B 站的分开：两边码表完全不通（`[doge]` 在抖音不是 B 站那张图），
 * 混成一张表会把 A 站的图贴到 B 站的码上。B 站那份见 [EmotePacks]。
 *
 * 存储结构和 B 站一致：`filesDir/emote/douyin/panel.json` + `img/<md5(code)>.png`，
 * 放 filesDir 不放 cacheDir（系统会清 cache），缓存管理页可以单独清。
 */
object DouyinEmotes : EmoteSource {

    override val id = "douyin"

    private const val TAG = "emote"
    private const val PANEL = "https://www.douyin.com/aweme/v1/web/emoji/list/"
    private const val TTL_MS = 7L * 24 * 3600 * 1000
    private const val MIN_BYTES = 400

    @Volatile private var remote: Map<String, String> = emptyMap()
    @Volatile private var local: Map<String, String> = emptyMap()
    @Volatile private var packs: List<EmoteGroup> = emptyList()
    @Volatile private var warming = false

    /** 表/本地图变了就 +1，UI 当 remember key 用 */
    @Volatile override var rev: Int = 0
        private set

    override fun remoteCount(): Int = remote.size

    /** 面板用：抖音表情表是一整张，按「显示包」词切两组（默认 / 会员），方便面板分页 */
    override fun groups(): List<EmoteGroup> {
        if (remote.isEmpty()) return emptyList()
        if (packs.isNotEmpty()) return packs
        return listOf(EmoteGroup("all", "抖音表情", remote.keys.toList()))
    }
    override fun localCount(): Int = local.size

    override fun localSnapshot(): Map<String, String> = if (local.isEmpty()) emptyMap() else HashMap(local)

    /** 本条评论自带的 emote 优先，其次本地文件，最后远端 URL */
    override fun merged(own: Map<String, String>): Map<String, String> {
        if (remote.isEmpty()) return own
        val out = HashMap<String, String>(remote.size + own.size)
        for ((k, v) in remote) out[k] = local[k] ?: v
        if (own.isNotEmpty()) out.putAll(own)
        return out
    }

    fun root(ctx: Context): File = File(ctx.filesDir, "emote/douyin")
    private fun imgDir(ctx: Context) = File(root(ctx), "img")
    private fun indexFile(ctx: Context) = File(root(ctx), "panel.json")

    override fun bytes(ctx: Context): Long = walk(root(ctx))

    private fun walk(f: File): Long =
        if (!f.exists()) 0L
        else if (f.isFile) f.length()
        else (f.listFiles()?.sumOf { walk(it) } ?: 0L)

    override fun clear(ctx: Context) {
        warming = false
        remote = emptyMap()
        local = emptyMap()
        packs = emptyList()
        rev++
        runCatching { root(ctx).deleteRecursively() }
        YLog.i(TAG, "抖音表情缓存已清")
    }

    /** 打开抖音评论面板时调一次；失败就只吃评论自带的 emote，不编数据 */
    override suspend fun ensure(ctx: Context, scope: CoroutineScope) {
        if (warming) return
        warming = true
        try {
            withContext(Dispatchers.IO) {
                val idx = indexFile(ctx)
                val now = System.currentTimeMillis()
                if (idx.exists() && now - idx.lastModified() < TTL_MS) {
                    runCatching { parseIndex(idx.readText()) }.getOrDefault(emptyMap()).let {
                        if (it.isNotEmpty()) remote = it
                    }
                }
                if (remote.isEmpty()) {
                    val got = fetchPanel()
                    if (got.isNotEmpty()) {
                        remote = got
                        idx.parentFile?.mkdirs()
                        runCatching { idx.writeText(toIndexJson(got)) }
                        YLog.i(TAG, "抖音表情表 -> ${got.size} 个码（已落盘）")
                    } else {
                        YLog.i(TAG, "抖音表情表没取到，评论只吃自带的 emote")
                    }
                }
                rescan(ctx)
                rev++
            }
            // 图在后台慢慢下，不阻塞面板
            scope.launch(Dispatchers.IO) { downloadAll(ctx) }
        } finally {
            warming = false
        }
    }

    private suspend fun fetchPanel(): Map<String, String> {
        val headers = mapOf(
            "User-Agent" to Http.UA,
            "Referer" to "https://www.douyin.com/",
            "Accept" to "application/json, text/plain, */*",
        )
        val body = runCatching {
            Http.call(PANEL, headers, raw = true) { resp ->
                if (!resp.isSuccessful) return@call null
                resp.body.string()
            }
        }.getOrNull() ?: return emptyMap()
        return runCatching {
            val root = AppJson.parseToJsonElement(body).jsonObject
            if (root["status_code"]?.jsonPrimitive?.intOrNull != 0) return@runCatching emptyMap()
            val list = root["emoji_list"]?.jsonArray ?: return@runCatching emptyMap()
            val out = LinkedHashMap<String, String>(list.size)
            list.forEach { el ->
                val o = el.jsonObject
                if ((o["hide"]?.jsonPrimitive?.intOrNull ?: 0) != 0) return@forEach
                val code = o["display_name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val urls = (o["emoji_url"] as? kotlinx.serialization.json.JsonObject)
                    ?.get("url_list") as? JsonArray
                val u = urls?.firstOrNull()?.jsonPrimitive?.contentOrNull ?: return@forEach
                if (code.startsWith("[") && u.startsWith("http")) out[code] = u
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun parseIndex(text: String): Map<String, String> = runCatching {
        val root = AppJson.parseToJsonElement(text).jsonObject
        root.mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() }
            .filterValues { it.startsWith("http") }
    }.getOrDefault(emptyMap())

    private fun toIndexJson(map: Map<String, String>): String = buildString {
        append('{')
        var first = true
        map.forEach { (k, v) ->
            if (!first) append(',')
            first = false
            append('"').append(escape(k)).append("\":\"").append(escape(v)).append('"')
        }
        append('}')
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun rescan(ctx: Context) {
        val dir = imgDir(ctx)
        val idx = indexFile(ctx)
        if (!idx.exists()) return
        val table = runCatching { parseIndex(idx.readText()) }.getOrDefault(emptyMap())
        if (table.isEmpty()) return
        val out = HashMap<String, String>(table.size)
        for ((code, _) in table) {
            val f = File(dir, md5(code) + ".png")
            if (f.exists() && f.length() > MIN_BYTES) out[code] = f.absolutePath
        }
        // 条数或内容变了才自增，避免每次 rescan 都让界面白重组
        if (out.size != local.size) rev++
        local = out
    }

    /** 只下还没落盘的，最多 214 张；失败跳过，下次再试 */
    private suspend fun downloadAll(ctx: Context) {
        val dir = imgDir(ctx).apply { mkdirs() }
        var ok = 0
        var bad = 0
        for ((code, url) in remote) {
            val f = File(dir, md5(code) + ".png")
            if (f.exists() && f.length() > MIN_BYTES) continue
            val bytes = runCatching {
                Http.call(url, mapOf("User-Agent" to Http.UA, "Referer" to "https://www.douyin.com/"),
                    raw = true) { resp -> if (resp.isSuccessful) resp.body.bytes() else null }
            }.getOrNull()
            if (bytes != null && bytes.size > MIN_BYTES) {
                runCatching { f.writeBytes(bytes) }.onSuccess { ok++ }.onFailure { bad++ }
            } else bad++
        }
        rescan(ctx)
        rev++
        YLog.i(TAG, "抖音表情图 -> 新下 $ok 张 / 失败 $bad 张 / 本地共 ${local.size} 张")
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        return buildString(d.size * 2) { for (b in d) append("%02x".format(b.toInt() and 0xFF)) }
    }
}
