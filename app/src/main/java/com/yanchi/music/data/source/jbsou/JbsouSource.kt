package com.yanchi.music.data.source.jbsou

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 煎饼搜 jbsou.cn（0.13.26 接入）。这是个「多平台链接解析 + 搜索」站，不是网盘分享站。
 *
 * 之前判它「要 mk_visit Cookie + 多站聚合解析」只对了一半，实测 2026-12-10 的完整链路：
 *
 *  1. 首次 GET https://www.jbsou.cn/ 拿到 494 字节的壳页，页面 JS 自己种 Cookie：
 *     document.cookie="mk_visit=<时间戳>-<随机>;path=/;max-age=43200" 然后 location.replace("/")。
 *     所以必须先取一次这个值，后续请求都带上，否则永远只拿到壳页。
 *  2. 搜索：POST https://www.jbsou.cn/ 表单 {input, filter=name, type, page}
 *     → {"data":[{songid, name, artist, link, url:"api.php?get=url&type=wy&id=<id>&sign=<签名>&t=<时间戳>", lrc, cover}]}
 *     type 可选 netease / qq / kugou / kuwo / wangpan。
 *  3. 取流：GET https://www.jbsou.cn/api.php?get=url&...（带 mk_visit）
 *     → 302 到网易云 CDN 的 mp3。实测那条是 320kbps / 48kHz 的 MPEG ADTS，不是 128k 试听。
 *
 * 签名里带 t=<秒级时间戳>，只在短时间内有效，所以 url 存在 Song.extra 里、每次播放现取，
 * 过期了就用 songid 重新问一次。
 */
class JbsouSource : MusicSource {

    override val id = "jbsou"
    override val displayName = "煎饼搜"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val ua =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/142.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var cookie: String? = null

    @Volatile
    private var cookieAt: Long = 0L

    private val host = "https://www.jbsou.cn"

    private fun client() = Http.rawClient.newBuilder()
        .followRedirects(true)
        .followSslRedirects(true)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** mk_visit 有效期 12 小时，这里每 30 分钟主动换一次，失败就当场重取 */
    private fun ensureCookie(): String {
        val now = System.currentTimeMillis()
        cookie?.let { if (now - cookieAt < 30L * 60 * 1000) return it }
        val req = Request.Builder().url("$host/")
            .header("User-Agent", ua)
            .build()
        client().newCall(req).execute().use { resp ->
            val body = resp.body.string()
            val m = Regex("""mk_visit=([0-9]+-[0-9a-f]+)""").find(body)
                ?: throw IOException("没取到 mk_visit（${body.length}B）")
            val c = "mk_visit=${m.groupValues[1]}"
            cookie = c
            cookieAt = now
            YLog.i(id, "取到 mk_visit: ${c.take(22)}…")
            return c
        }
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.EXHIGH, Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            // 先问网易云，条数太少再补一轮 QQ；两个平台的结果合并，type 记进 extra
            val wy = query(keyword, type = "netease", page = page)
            val merged = if (wy.size < 4) wy + query(keyword, type = "qq", page = page) else wy
            val songs = merged
                .distinctBy { it.second }
                .take(size)
                .map { (type, o) ->
                    val songId = o["songid"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val rel = o["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    Song(
                        id = songId.ifBlank { rel },
                        sourceId = id,
                        title = o["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                        artist = o["artist"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                        album = "",
                        coverUrl = null,
                        durationMs = 0L,
                        // type|相对取流地址：播放时带 cookie 去换 302
                        extra = "$type|$rel",
                    )
                }
                .filter { it.title.isNotBlank() && it.extra.contains("|api.php") }
            YLog.i(id, "搜索 $keyword -> ${songs.size} 条（wy=${wy.size}）")
            songs
        }

    /** 一次搜索请求，返回 (type, 单条 JSON) */
    private fun query(keyword: String, type: String, page: Int): List<Pair<String, kotlinx.serialization.json.JsonObject>> {
        val body = FormBody.Builder()
            .add("input", keyword)
            .add("filter", "name")
            .add("type", type)
            .add("page", (page + 1).toString())
            .build()
        val req = Request.Builder().url("$host/")
            .header("User-Agent", ua)
            .header("Referer", "$host/")
            .header("Cookie", ensureCookie())
            .header("X-Requested-With", "XMLHttpRequest")
            .post(body)
            .build()
        return client().newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val raw = resp.body.string()
            val arr = json.parseToJsonElement(raw).jsonObject["data"] as? kotlinx.serialization.json.JsonArray
                ?: return emptyList()
            arr.mapNotNull { it as? kotlinx.serialization.json.JsonObject }.map { type to it }
        }
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val type = song.extra.substringBefore('|').ifBlank { "netease" }
            var rel = song.extra.substringAfter('|', "")

            fun fetch(path: String): String? = runCatching {
                val req = Request.Builder().url(if (path.startsWith("http")) path else "$host/$path")
                    .header("User-Agent", ua)
                    .header("Referer", "$host/")
                    .header("Cookie", ensureCookie())
                    // 只要重定向后的真实地址，别把整首歌拖下来
                    .header("Range", "bytes=0-1")
                    .build()
                client().newCall(req).execute().use { resp ->
                    val finalUrl = resp.request.url.toString()
                    if (!finalUrl.contains("jbsou.cn")) finalUrl else null
                }
            }.getOrElse {
                YLog.w(id, "取流失败 ${song.title}: ${it.message}")
                null
            }.also { url ->
                if (url != null) YLog.i(id, "直链 ${song.title} -> ${url.take(80)}…")
            }

            var url = fetch(rel)
            if (url == null && song.id.isNotBlank()) {
                // 签名过期（t= 是秒级时间戳），拿 songid 重新问一次
                YLog.i(id, "签名可能过期，按 songid 重取: ${song.id}")
                val fresh = runCatching { query(song.id, type, 0) }.getOrDefault(emptyList())
                    .firstOrNull()?.second?.get("url")?.jsonPrimitive?.contentOrNull
                if (fresh != null) {
                    rel = fresh
                    url = fetch(fresh)
                }
            }
            if (url.isNullOrBlank()) {
                YLog.w(id, "拿不到可播地址: ${song.title}")
                return@withContext null
            }
            StreamInfo(
                url = url!!.replace("http://", "https://"),
                quality = Quality.EXHIGH,
                sizeBytes = 0L,
                format = "mp3",
            )
        }

    override suspend fun lyric(song: Song): String? = null
}
