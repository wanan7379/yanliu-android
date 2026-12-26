package com.yanchi.music.data.source.decl

import com.yanchi.music.core.bridge.JsRunner
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 「脚本源」：源的能力写成 JS，在目标站点的页面里跑，返回 JSON。
 *
 * 和 [DeclarativeSource] 的分工：
 * - 声明式配置负责「一条请求 → 一份字段映射」这种规整活，改起来不用碰代码；
 * - 脚本源负责配置语言表达不了的活：页面现算的签名（`a_bogus`/`xm-sign`/`wbi`）、
 *   加密请求体与解密响应（网易 eapi、喜马拉雅 playUrlList）、多步串起来的流程、
 *   甚至 protobuf（B 站弹幕）。
 *
 * 两边不是二选一：能配置就配置，配置卡住了再把这一段写成脚本。[JsRunner] 负责
 * 开页面、注入、执行、拿结果；[JsRunner] 的 KDoc 里写了为什么必须在目标 origin 里跑。
 *
 * ## 脚本约定
 *
 * 脚本里挂一个 `VG` 对象，宿主按名字调用，参数是一个普通对象：
 *
 * ```js
 * var VG = {
 *   async search(a) {            // a = {keyword, page, size}
 *     const r = await fetch(...)  // 同源，带 cookie
 *     return [{ id, title, artist, album, cover, durationMs, extra, paid }]
 *   },
 *   async stream(a) {            // a = {song:{id,title,artist,extra}, quality}
 *     return { url, quality:'STANDARD', format:'m4a', headers:{...} }
 *   },
 *   async albumCards(a) {},      // a = {kind, keyword, size} -> [{id,name,cover,artist,size}]
 *   async albumDetail(a) {},     // a = {id} -> {id,name,cover,artist,description,total,songs:[...]}
 *   async lyric(a) {}            // a = {song} -> 文本或 null
 * }
 * ```
 *
 * 返回值一律走 JSON；抛异常就当作这次调用失败，日志里能看到脚本自己的报错消息。
 */
class JsSource(
    override val id: String,
    override val displayName: String,
    /** 在哪个页面里跑：同源 + 借这个站的浏览器身份 */
    private val pageUrl: String,
    /** 脚本全文 */
    private val script: String,
    /** 灌哪一份登录态；null = 不灌 */
    private val cookieHost: String?,
    private val group: String = SourceSpec.GROUP_AGGREGATE,
    private val note: String = "脚本源",
    private val login: Boolean = false,
    override val kinds: Set<MediaKind> = setOf(MediaKind.AUDIO),
    private val qualities: List<Quality> = listOf(Quality.STANDARD, Quality.HIGH, Quality.EXHIGH),
    private val timeoutMs: Long = 30_000,
    private val mobileUa: Boolean = true,
) : MusicSource {

    private val log: String get() = "js/$id"

    override val spec = SourceSpec(
        id = id,
        displayName = displayName,
        group = group,
        note = note,
        musicdlClient = null,
        probeUrl = pageUrl,
        login = login,
        kinds = kinds,
    )

    // ---------------- 与脚本的桥 ----------------

    private suspend fun call(fn: String, arg: JsonObject): String? =
        JsRunner.run(
            pageUrl = pageUrl,
            script = script,
            call = "VG.$fn($arg)",
            cookieHost = cookieHost,
            mobileUa = mobileUa,
            timeoutMs = timeoutMs,
        )

    /** 只认脚本明确吐回来的数组；普通返回 null 表示脚本没实现这一层 */
    private fun arrayOf(text: String?, what: String): JsonArray? {
        if (text == null) return null
        if (text.startsWith("{\"__error\"")) {
            YLog.w(log, "$id $what 脚本报错：${text.take(200)}")
            return null
        }
        return runCatching { AppJson.parseToJsonElement(text).jsonArray }.onFailure {
            YLog.w(log, "$id $what 返回的不是数组：${text.take(120)}")
        }.getOrNull()
    }

    private fun objectOf(text: String?, what: String): JsonObject? {
        if (text == null) return null
        if (text.startsWith("{\"__error\"")) {
            YLog.w(log, "$id $what 脚本报错：${text.take(200)}")
            return null
        }
        return runCatching { AppJson.parseToJsonElement(text).jsonObject }.onFailure {
            YLog.w(log, "$id $what 返回的不是对象：${text.take(120)}")
        }.getOrNull()
    }

    private fun songOf(o: JsonObject): Song? {
        val sid = o["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val title = o["title"]?.jsonPrimitive?.contentOrNull ?: return null
        return Song(
            id = sid,
            sourceId = id,
            title = title,
            artist = o["artist"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            album = o["album"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            // 脚本可能给 `//host/x.jpg`（协议相对），补成 https；已经是全 URL 的原样用
            coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull?.let { c ->
                if (c.startsWith("//")) "https:$c" else c
            },
            durationMs = (o["durationMs"]?.jsonPrimitive?.longOrNull
                ?: ((o["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000).toLong()),
            extra = o["extra"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            paid = o["paid"]?.jsonPrimitive?.contentOrNull?.let { it == "1" || it.equals("true", true) } ?: false,
        )
    }

    // ---------------- MusicSource ----------------

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> {
        val arg = buildJsonObject {
            put("keyword", keyword)
            put("page", page)
            put("size", size)
        }
        val arr = arrayOf(call("search", arg), "search") ?: return emptyList()
        val songs = arr.mapNotNull { (it as? JsonObject)?.let(::songOf) }
        YLog.i(log, "$id 搜「$keyword」-> ${songs.size} 条（脚本）")
        return songs
    }

    override suspend fun albumCards(
        kind: MediaKind,
        keyword: String,
        size: Int,
        page: Int,
    ): List<com.yanchi.music.data.model.AlbumHit> {
        val arg = buildJsonObject {
            put("kind", kind.name)
            put("keyword", keyword)
            put("size", size)
            put("page", page)
        }
        val arr = arrayOf(call("albumCards", arg), "albumCards") ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val cid = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            com.yanchi.music.data.model.AlbumHit(
                id = cid,
                name = name,
                coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull,
                artist = o["artist"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                size = o["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                sourceId = id,
                kind = kind.name.lowercase(),
                paid = o["paid"]?.jsonPrimitive?.contentOrNull.let { it == "1" || it == "true" },
            )
        }
    }

    override suspend fun albumDetail(id: String): com.yanchi.music.data.model.AlbumDetail? {
        val arg = buildJsonObject { put("id", id) }
        val o = objectOf(call("albumDetail", arg), "albumDetail") ?: return null
        val songs = (o["songs"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::songOf) }.orEmpty()
        val name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (songs.isEmpty() && name.isBlank()) return null
        return com.yanchi.music.data.model.AlbumDetail(
            id = id,
            name = name,
            coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull,
            artist = o["artist"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            sourceId = this.id,
            description = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            totalCount = o["total"]?.jsonPrimitive?.longOrNull ?: songs.size.toLong(),
            songs = songs,
            note = o["note"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            kind = o["kind"]?.jsonPrimitive?.contentOrNull ?: kinds.firstOrNull()?.name?.lowercase() ?: "album",
        )
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? {
        val arg = buildJsonObject {
            put("quality", preferred.name)
            put(
                "song",
                buildJsonObject {
                    put("id", song.id)
                    put("title", song.title)
                    put("artist", song.artist)
                    put("album", song.album)
                    put("extra", song.extra)
                },
            )
        }
        val o = objectOf(call("stream", arg), "stream") ?: return null
        val url = o["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") } ?: return null
        val headers = (o["headers"] as? JsonObject)?.mapValues {
            it.value.jsonPrimitive.contentOrNull.orEmpty()
        }.orEmpty()
        val q = o["quality"]?.jsonPrimitive?.contentOrNull
            ?.let { name -> runCatching { Quality.valueOf(name) }.getOrNull() } ?: Quality.STANDARD
        return StreamInfo(
            url = url,
            quality = q,
            sizeBytes = o["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            format = o["format"]?.jsonPrimitive?.contentOrNull ?: "m4a",
            headers = headers,
        )
    }

    override suspend fun lyric(song: Song): String? {
        val arg = buildJsonObject {
            put(
                "song",
                buildJsonObject {
                    put("id", song.id)
                    put("title", song.title)
                    put("artist", song.artist)
                    put("extra", song.extra)
                },
            )
        }
        val text = call("lyric", arg) ?: return null
        if (text.startsWith("{\"__error\"") || text == "null") return null
        // 脚本可以直接回 JSON 字符串（`"..."`），也可以回原文；两种都收
        return if (text.startsWith("\"")) {
            runCatching { AppJson.parseToJsonElement(text).jsonPrimitive.contentOrNull }.getOrNull()
        } else text
    }

    override fun supportedQualities(): List<Quality> = qualities
}
