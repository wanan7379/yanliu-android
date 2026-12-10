package com.yanchi.music.data.source.lrts

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.bridge.HiddenWeb
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import java.net.URLEncoder

/**
 * 懒人听书（有声书）。
 *
 * 实测 2026-12-10（登录态：CookieStore 里 `m.lrts.me` 的 TDC_itoken/token/token.sig）：
 *  - 搜索 `ajax/search?keyWord=&page=&type=0` → data.bookResult.list[]（id/name/cover/announcer），
 *    参数名是 **keyWord**（大写 W），写成 keyword 会被当成没登录。
 *  - 章节 `ajax/getBookMenu?bookId=` → 97 集，每集 sectionId / name / length / tmeId。
 *  - **取流没有 HTTP 接口**：book 页 200KB 的 SSR HTML 里 tencentmusic/.m4a/vkey 出现 0 次，
 *    getSectionUrl / getPlayUrl / getListenUrl / getSectionInfo 全是 404。
 *    音频托管在腾讯音乐长音频 CDN，URL 由页面现场签。所以取流走 [HiddenWeb]：
 *    在 WebView 里打开书页 → 点第 N 集 → 劫 `vb.stream.tencentmusic.com/long/...m4a?ttl=86400000`。
 *    抓到的 URL 24 小时有效，缓存起来复用（见 urls map）。
 */
class LrtsSource : MusicSource {
    override val id = "lrts"
    override val displayName = "懒人听书"

    private val json = Json { ignoreUnknownKeys = true }

    /** bookId|index -> 直链（含拿到的时刻），ttl 24h 内复用，省一次 WebView */
    private val urls = HashMap<String, Pair<String, Long>>()

    private fun ua() = "Mozilla/5.0 (Linux; Android 13; PGT-AN10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private fun api(path: String): JsonObject? {
        val req = Request.Builder()
            .url("https://m.lrts.me/ajax/$path")
            .get()
            .apply {
                header("User-Agent", ua())
                header("Referer", "https://m.lrts.me/")
                header("X-Requested-With", "XMLHttpRequest")
                header("Accept", "application/json, text/javascript, */*; q=0.01")
                CookieStore.cookieFor("m.lrts.me")?.let { header("Cookie", it) }
            }
            .build()
        return runCatching {
            Http.rawClient.newCall(req).execute().use { resp ->
                val body = resp.body.string()
                YLog.i("lrts", "$path -> ${resp.code} ${body.length}B")
                json.parseToJsonElement(body).jsonObject
            }
        }.getOrNull()
    }

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val kw = URLEncoder.encode(keyword, "utf-8")
            val root = api("search?keyWord=$kw&page=${page + 1}&type=0") ?: return@withContext emptyList()
            val data = root["data"]?.jsonObject ?: return@withContext emptyList()
            val out = mutableListOf<Song>()
            listOf("bookResult", "albumResult", "readResult").forEach { key ->
                val arr = (data[key]?.jsonObject?.get("list") as? JsonArray) ?: return@forEach
                arr.mapNotNull { it as? JsonObject }.forEach { o ->
                    val bookId = o["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    out += Song(
                        id = bookId,
                        sourceId = id,
                        title = name,
                        artist = o["announcer"]?.jsonPrimitive?.contentOrNull
                            ?: o["nickName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        album = "",
                        coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull
                            ?.replace("http://", "https://"),
                        durationMs = (o["length"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
                        // extra 约定：`book` 表示这是一本书（点进去拿章节），
                        // `bookId|index` 表示具体的某一集
                        extra = "book",
                    )
                }
            }
            out.distinctBy { it.id }.take(size)
        }

    /** 书 → 章节列表（进专辑页用） */
    suspend fun bookDetail(bookId: String): AlbumDetail? = withContext(Dispatchers.IO) {
        val detail = api("getBookDetail?bookId=$bookId")
            ?.let { it["data"]?.jsonObject?.get("detail")?.jsonObject }
        val menu = api("getBookMenu?bookId=$bookId") ?: return@withContext null
        val arr = (menu["list"] as? JsonArray) ?: return@withContext null
        val songs = arr.mapNotNull { it as? JsonObject }.mapIndexedNotNull { index, o ->
            val sid = o["sectionId"]?.jsonPrimitive?.contentOrNull
                ?: o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
            Song(
                id = sid,
                sourceId = id,
                title = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                artist = detail?.get("announcer")?.jsonPrimitive?.contentOrNull.orEmpty(),
                album = detail?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = detail?.get("cover")?.jsonPrimitive?.contentOrNull
                    ?.replace("http://", "https://"),
                durationMs = (o["length"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
                extra = "$bookId|$index",
                // 实测 getBookMenu 每集带 payType/feeType/listenPrice：
                // 三体广播剧 payType=2（会员）→ 标；纯免费书三项都是 0
                paid = (o["payType"]?.jsonPrimitive?.intOrNull ?: 0) > 0 ||
                    (o["feeType"]?.jsonPrimitive?.intOrNull ?: 0) > 0 ||
                    (o["listenPrice"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: 0f) > 0f,
            )
        }
        val total = (menu["sections"]?.jsonPrimitive?.intOrNull ?: songs.size).toLong()
        AlbumDetail(
            id = bookId,
            name = detail?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
            coverUrl = detail?.get("cover")?.jsonPrimitive?.contentOrNull?.replace("http://", "https://"),
            artist = detail?.get("announcer")?.jsonPrimitive?.contentOrNull.orEmpty(),
            sourceId = id,
            kind = "audiobook",
            description = detail?.get("desc")?.jsonPrimitive?.contentOrNull.orEmpty(),
            totalCount = total,
            songs = songs,
            note = when {
                songs.isEmpty() -> "这本书没拿到章节"
                total > songs.size -> "共 $total 集 · web 端只开放前 ${songs.size} 集" +
                    "（全集目录要过腾讯人机验证，不做）· 播放时现签直链，24h 有效"
                else -> "共 ${songs.size} 集 · 播放时由网页现签直链（24h 有效）"
            },
        )
    }

    /**
     * 取流：只有「某一集」能取，书本身不能。
     * 顺序：内存缓存（24h）→ 隐藏 WebView 点那一集。
     */
    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? {
        val extra = song.extra
        if (!extra.contains('|')) return null
        val bookId = extra.substringBefore('|')
        val index = extra.substringAfter('|').toIntOrNull() ?: return null
        val key = "$bookId|$index"
        urls[key]?.let { (url, at) ->
            if (System.currentTimeMillis() - at < 23 * 3600_000L) {
                YLog.i("lrts", "用缓存直链 $key")
                return StreamInfo(url, Quality.STANDARD, 0L, "m4a",
                    mapOf("User-Agent" to ua(), "Referer" to "https://m.lrts.me/"))
            }
        }
        val url = HiddenWeb.lrtsStream(bookId, index) ?: run {
            YLog.w("lrts", "没劫到直链 $key")
            return null
        }
        urls[key] = url to System.currentTimeMillis()
        return StreamInfo(url, Quality.STANDARD, 0L, "m4a",
            mapOf("User-Agent" to ua(), "Referer" to "https://m.lrts.me/"))
    }

    override suspend fun lyric(song: Song): String? = null

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)
}
