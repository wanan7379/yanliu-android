package com.yanchi.music.data.social

import android.content.Context
import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest

/**
 * 平台表情包：码表 + 本地图缓存。
 *
 * 为什么要这一层：评论正文里的 `[笑哭]`、`[doge_金箍]` 这类码，只有「这条评论自己带了
 * `content.emote`」时才有图；同一句话换个评论就没图了。B 站有全局表情面板
 * （`x/emote/user/panel/web?business=reply`，需要登录态），一次能拿全部包的码 → 图。
 *
 * 三份数据：
 *  1. `remote`：码 → 远端 PNG（面板接口给的）；
 *  2. `local`：码 → 本地文件绝对路径（下载过的，渲染优先用它，断网也能显示）；
 *  3. 磁盘：`filesDir/emote/bilibili/panel.json`（7 天有效）+ `img/<md5(code)>.png`。
 *
 * 为什么不放 cacheDir：系统会在存储紧张时清 cacheDir，表情是「小、固定、长期复用」的东西，
 * 放 filesDir 才稳；缓存管理页单独列它一组，用户可以手动清。
 */
object EmotePacks {
    private const val TAG = "emote"
    private const val PLATFORM = "bilibili"
    private const val PANEL = "https://api.bilibili.com/x/emote/user/panel/web?business=reply"
    private const val TTL_MS = 7L * 24 * 3600 * 1000
    private const val MIN_BYTES = 500          // 小于这个字节的图基本是空壳
    private const val REENSURE_MS = 60_000L    // 同一次会话里别反复打接口

    @Volatile private var remote: Map<String, String> = emptyMap()
    @Volatile private var local: Map<String, String> = emptyMap()
    @Volatile private var warming = false
    @Volatile private var lastEnsureAt = 0L

    /** 表/本地图有变化就 +1；UI 拿它当 remember key，表情从远端 URL 切到本地文件时会重算 */
    @Volatile var rev: Int = 0
        private set

    fun remoteCount(): Int = remote.size
    fun localCount(): Int = local.size

    /**
     * 「码 → 本地 PNG 绝对路径」的快照（拷贝，别让调用方拿到可变引用）。
     * 弹幕层拿它切段 + 直接 decodeFile 画图：弹幕不走网络，只用已经落盘的图。
     */
    fun localSnapshot(): Map<String, String> = if (local.isEmpty()) emptyMap() else HashMap(local)

    /**
     * 渲染用的合并表：本条自带的 emote 一律优先（接口给的这张图最准），
     * 其次本地文件，最后远端 URL。表空就原样返回 own。
     */
    fun merged(own: Map<String, String>): Map<String, String> {
        if (remote.isEmpty()) return own
        val out = HashMap<String, String>(remote.size + own.size)
        for ((k, v) in remote) out[k] = local[k] ?: v
        if (own.isNotEmpty()) out.putAll(own)
        return out
    }

    fun root(ctx: Context): File = File(ctx.filesDir, "emote/$PLATFORM")
    private fun imgDir(ctx: Context) = File(root(ctx), "img")
    private fun indexFile(ctx: Context) = File(root(ctx), "panel.json")

    fun bytes(ctx: Context): Long = walk(root(ctx))

    fun clear(ctx: Context) {
        warming = false
        remote = emptyMap()
        local = emptyMap()
        rev++
        lastEnsureAt = 0L
        runCatching { root(ctx).deleteRecursively() }
        YLog.i(TAG, "表情缓存已清")
    }

    /** 打开评论面板时调一次：有登录态就拉面板 → 落盘码表 → 后台把图下下来 */
    suspend fun ensure(ctx: Context, scope: CoroutineScope, onUpdate: (() -> Unit)? = null) {
        if (warming) return
        val now = System.currentTimeMillis()
        if (remote.isNotEmpty() && now - lastEnsureAt < REENSURE_MS) return
        warming = true
        try {
            withContext(Dispatchers.IO) {
                val idx = indexFile(ctx)
                val fresh = idx.exists() && now - idx.lastModified() < TTL_MS
                if (fresh) {
                    runCatching { parseIndex(idx.readText()) }.getOrDefault(emptyMap()).let {
                        if (it.isNotEmpty()) remote = it
                    }
                }
                if (!fresh || remote.isEmpty()) {
                    val got = fetchPanel()
                    if (got.isNotEmpty()) {
                        remote = got
                        idx.parentFile?.mkdirs()
                        runCatching { idx.writeText(toIndexJson(got)) }
                        YLog.i(TAG, "表情面板 -> ${got.size} 个码（已落盘）")
                    } else if (remote.isEmpty()) {
                        YLog.i(TAG, "表情面板没取到（未登录或接口空），只吃评论自带的 emote")
                    }
                }
                rescan(ctx)
                rev++
                onUpdate?.invoke()
                lastEnsureAt = System.currentTimeMillis()
            }
            // 图下载走后台，不挡面板首屏
            if (remote.isNotEmpty() && local.size < remote.size) {
                scope.launch(Dispatchers.IO) {
                    warm(ctx)
                    rev++
                    onUpdate?.invoke()
                }
            }
        } finally {
            warming = false
        }
    }

    /** 后台把缺的图一张张下下来；已存在的跳过 */
    private suspend fun warm(ctx: Context) {
        val dir = imgDir(ctx).apply { mkdirs() }
        var ok = 0
        var fail = 0
        for ((code, url) in remote) {
            val f = File(dir, md5(code) + ".png")
            if (f.length() >= MIN_BYTES.toLong()) continue
            val bytes = runCatching { download(url) }.getOrNull()
            if (bytes != null && bytes.size >= MIN_BYTES) {
                runCatching { f.writeBytes(bytes) }.onSuccess { ok++ }
            } else {
                fail++
            }
        }
        rescan(ctx)
        YLog.i(TAG, "表情图下载完成：新下 $ok 张 / 失败 $fail，本地共 ${local.size} 张")
    }

    private fun download(url: String): ByteArray? {
        val call = Http.newCall(url, headers = mapOf("Referer" to "https://www.bilibili.com/"), raw = true)
        return runCatching {
            call.execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
        }.getOrNull()
    }

    /** 重建 code → 本地文件索引（只查磁盘，不下载） */
    private fun rescan(ctx: Context) {
        val dir = imgDir(ctx)
        if (!dir.isDirectory) { local = emptyMap(); return }
        val out = HashMap<String, String>(remote.size)
        for (code in remote.keys) {
            val f = File(dir, md5(code) + ".png")
            if (f.length() >= MIN_BYTES.toLong()) out[code] = f.absolutePath
        }
        local = out
    }

    private suspend fun fetchPanel(): Map<String, String> {
        val cookie = AuthHeaders.cookie("https://www.bilibili.com")
        val body = runCatching {
            Http.call(
                PANEL,
                headers = buildMap {
                    put("Referer", "https://www.bilibili.com/")
                    put("User-Agent", Http.UA)
                    if (cookie.isNotBlank()) put("Cookie", cookie)
                },
            ) { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        }.getOrNull() ?: return emptyMap()
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyMap()
        if (root["code"]?.jsonPrimitive?.intOrNull != 0) {
            YLog.w(TAG, "表情面板 code=${root["code"]} ${root["message"]?.jsonPrimitive?.contentOrNull}")
            return emptyMap()
        }
        val packages = (root["data"] as? JsonObject)?.get("packages") as? JsonArray ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (p in packages) {
            val pkg = p as? JsonObject ?: continue
            val emotes = pkg["emote"] as? JsonArray ?: continue
            for (e in emotes) {
                val o = e as? JsonObject ?: continue
                val code = o["text"]?.jsonPrimitive?.contentOrNull ?: continue
                val url = o["url"]?.jsonPrimitive?.contentOrNull ?: continue
                if (code.isBlank() || url.startsWith("http").not()) continue
                out[code] = url
            }
        }
        return out
    }

    private fun parseIndex(text: String): Map<String, String> {
        val o = AppJson.parseToJsonElement(text).jsonObject
        val out = LinkedHashMap<String, String>()
        for ((k, v) in o) {
            val u = v.jsonPrimitive.contentOrNull ?: continue
            if (k.isNotBlank() && u.startsWith("http")) out[k] = u
        }
        return out
    }

    private fun toIndexJson(map: Map<String, String>): String = buildString {
        append('{')
        map.entries.forEachIndexed { i, (k, v) ->
            if (i > 0) append(',')
            append('"').append(k.replace("\\", "\\\\").replace("\"", "\\\"")).append("\":")
            append('"').append(v.replace("\\", "\\\\").replace("\"", "\\\"")).append('"')
        }
        append('}')
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }

    private fun walk(f: File): Long {
        if (!f.exists()) return 0L
        if (f.isFile) return f.length()
        var n = 0L
        f.listFiles()?.forEach { n += walk(it) }
        return n
    }
}
