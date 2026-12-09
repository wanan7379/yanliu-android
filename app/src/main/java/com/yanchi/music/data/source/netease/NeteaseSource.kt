package com.yanchi.music.data.source.netease

import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.crypto.EapiCrypto
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.ArtistDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.ArtistHit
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.Request
import kotlin.random.Random

/**
 * 网易云源。接口与参数取自 musicdl 的 NeteaseMusicClient：
 * 搜索走官方 cloudsearch/pc，直链走 interface3 的 eapi player/url/v1。
 */
class NeteaseSource : MusicSource {
    override val id = "netease"
    override val displayName = "网易云"

    private val json = Json { ignoreUnknownKeys = true }

    override fun supportedQualities(): List<Quality> = Quality.fallbackChain

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val form = FormBody.Builder()
                .add("s", keyword)
                .add("type", "1")
                .add("limit", size.toString())
                .add("offset", (page * size).toString())
                .build()
            val req = Request.Builder()
                .url(SEARCH_URL)
                .header("Referer", "https://music.163.com/")
                .post(form)
                .build()

            Http.client.newCall(req).execute().use { resp ->
                val body = resp.body.string()
                if (!resp.isSuccessful) {
                    YLog.w("netease", "search HTTP ${resp.code}: ${body.take(80)}")
                    return@withContext emptyList()
                }
                val root = json.parseToJsonElement(body).jsonObject
                val code = root["code"]?.jsonPrimitive?.intOrNull
                if (code != null && code != 200) {
                    // -462 是风控验证页，不是没搜到，必须分开记
                    YLog.w("netease", "search code=$code: ${body.take(120)}")
                }
                val songs = root["result"]?.jsonObject?.get("songs")?.jsonArray
                    ?: return@withContext emptyList()
                songs.mapNotNull { el ->
                    val o = el.jsonObject
                    val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                    Song(
                        id = id.toString(),
                        sourceId = this@NeteaseSource.id,
                        title = o["name"]?.jsonPrimitive?.contentOrNull ?: "",
                        artist = o["ar"]?.jsonArray?.joinToString(", ") {
                            it.jsonObject["name"]?.jsonPrimitive?.contentOrNull ?: ""
                        } ?: "",
                        album = o["al"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: "",
                        coverUrl = o["al"]?.jsonObject?.get("picUrl")?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.startsWith("http") },
                        durationMs = o["dt"]?.jsonPrimitive?.longOrNull ?: 0L,
                    )
                }
            }
        }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            val chain = Quality.fallbackChain.filter { it.rank <= preferred.rank }
            for (q in chain) {
                val info = requestStream(song.id, q)
                if (info != null) return@withContext info
            }
            null
        }

    private fun requestStream(songId: String, quality: Quality): StreamInfo? {
        val requestId = Random.nextLong(20_000_000L, 30_000_000L)
        val encodeType = if (quality == Quality.DOLBY) "mp4" else "flac"
        val payload = EapiCrypto.playerPayload(songId, quality.neteaseLevel(), encodeType, requestId)
        val params = EapiCrypto.encrypt(PLAYER_URL_PATH, payload)

        val form = FormBody.Builder().add("params", params).build()
        val req = Request.Builder()
            .url(PLAYER_URL)
            .header("Cookie", AuthHeaders.cookie(NETEASE_HOST, "os=pc; appver=; osver=; deviceId=pyncm!;"))
            .header("Referer", "https://music.163.com/")
            .post(form)
            .build()

        return Http.client.newCall(req).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                YLog.w("netease", "stream HTTP ${resp.code} id=$songId ${quality.name}")
                return null
            }
            val root = json.parseToJsonElement(body).jsonObject
            val first = root["data"]?.jsonArray?.firstOrNull()?.jsonObject
            if (first == null) {
                YLog.w("netease", "stream 无 data id=$songId ${quality.name}: ${body.take(100)}")
                return null
            }
            val code = first["code"]?.jsonPrimitive?.intOrNull ?: -1
            val url = first["url"]?.jsonPrimitive?.contentOrNull
            if (code != 200 || url.isNullOrBlank()) {
                YLog.w("netease", "stream 失败 id=$songId ${quality.name} code=$code url=${url?.take(50)}")
                return null
            }
            StreamInfo(
                url = url,
                quality = quality,
                sizeBytes = first["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                format = first["type"]?.jsonPrimitive?.contentOrNull ?: "mp3",
            )
        }
    }

    override suspend fun lyric(song: Song): String? = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("id", song.id)
            .add("cp", "false").add("tv", "0").add("lv", "0")
            .add("rv", "0").add("kv", "0")
            .build()
        val req = Request.Builder()
            .url(LYRIC_URL)
            .header("Referer", "https://music.163.com/")
            .post(form)
            .build()
        Http.client.newCall(req).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                YLog.w("netease", "lyric HTTP ${resp.code} id=${song.id}")
                return@withContext null
            }
            val root = json.parseToJsonElement(body).jsonObject
            val code = root["code"]?.jsonPrimitive?.intOrNull
            if (code != null && code != 200) YLog.w("netease", "lyric code=$code id=${song.id}")
            root["lrc"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
        }
    }


    /** 综合页「歌手」分区：同一个 cloudsearch，type=100 */
    suspend fun searchArtists(keyword: String, limit: Int = 6): List<ArtistHit> =
        withContext(Dispatchers.IO) {
            val root = postSearch(keyword, "100", limit) ?: return@withContext emptyList()
            val artists = root["result"]?.jsonObject?.get("artists")?.jsonArray ?: return@withContext emptyList()
            artists.mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                ArtistHit(
                    id = id.toString(),
                    name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    coverUrl = o["picUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") },
                    alias = o["alias"]?.jsonArray?.joinToString(" / ") {
                        it.jsonPrimitive.contentOrNull.orEmpty()
                    }.orEmpty(),
                    songCount = o["musicSize"]?.jsonPrimitive?.longOrNull ?: 0L,
                    albumCount = o["albumSize"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
        }

    /** 综合页「专辑」分区：同一个 cloudsearch，type=10 */
    suspend fun searchAlbums(keyword: String, limit: Int = 6): List<AlbumHit> =
        withContext(Dispatchers.IO) {
            val root = postSearch(keyword, "10", limit) ?: return@withContext emptyList()
            val albums = root["result"]?.jsonObject?.get("albums")?.jsonArray ?: return@withContext emptyList()
            albums.mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                AlbumHit(
                    id = id.toString(),
                    name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    coverUrl = (o["picUrl"] ?: o["blurPicUrl"])?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.startsWith("http") },
                    artist = o["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    size = o["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
        }

    /** 搜索类请求的公共壳：失败只记日志、返回 null，不把异常抛给上层分区 */
    private fun postSearch(keyword: String, type: String, limit: Int): JsonObject? {
        val form = FormBody.Builder()
            .add("s", keyword)
            .add("type", type)
            .add("limit", limit.toString())
            .add("offset", "0")
            .build()
        val req = Request.Builder()
            .url(SEARCH_URL)
            .header("Referer", "https://music.163.com/")
            .post(form)
            .build()
        return runCatching {
            Http.client.newCall(req).execute().use { resp ->
                val body = resp.body.string()
                if (!resp.isSuccessful) {
                    YLog.w("netease", "search type=$type HTTP ${resp.code}: ${body.take(80)}")
                    return null
                }
                val root = json.parseToJsonElement(body).jsonObject
                val code = root["code"]?.jsonPrimitive?.intOrNull
                if (code != null && code != 200) YLog.w("netease", "search type=$type code=$code")
                root
            }
        }.getOrNull()
    }


    /**
     * 专辑详情：GET /api/v1/album/{id}（免登录可用，实测 2026-12-09 返回 resourceState=true + songs）。
     * 注意不要用 /api/album/{id}，那个直接 -462 风控。
     */
    /** 音乐人页：热门歌曲 + 简介 + 专辑。接口带登录 Cookie 才过风控，未登录会回 -462 */
    suspend fun artistDetail(artistId: String): ArtistDetail? = withContext(Dispatchers.IO) {
        fun fetch(path: String): JsonObject? {
            val req = Request.Builder().url("${NETEASE_HOST}$path")
                .header("Referer", "https://music.163.com/")
                .get().build()
            val body = runCatching {
                Http.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) { YLog.w("netease", "artist $path HTTP ${resp.code}"); null }
                    else resp.body.string()
                }
            }.getOrNull() ?: return null
            return runCatching {
                val root = json.parseToJsonElement(body).jsonObject
                if (root["code"]?.jsonPrimitive?.intOrNull != 200) {
                    YLog.w("netease", "artist $path code=${root["code"]}")
                    null
                } else root
            }.getOrNull()
        }

        val root = fetch("/api/v1/artist/$artistId") ?: return@withContext null
        val a = root["artist"]?.jsonObject ?: return@withContext null
        val name = a["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val alias = a["alias"]?.jsonArray?.joinToString(" / ") { it.jsonPrimitive.contentOrNull.orEmpty() }.orEmpty()
        val pic = (a["picUrl"] ?: a["img1v1Url"])?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }
        val brief = (a["briefDesc"]?.jsonPrimitive?.contentOrNull.orEmpty()).trim()

        val songs = (root["hotSongs"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val ar = (o["ar"] as? JsonArray)?.firstOrNull()?.jsonObject
            val al = o["al"] as? JsonObject
            Song(
                id = id.toString(), sourceId = this@NeteaseSource.id,
                title = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                artist = ar?.get("name")?.jsonPrimitive?.contentOrNull ?: name,
                album = al?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = al?.get("picUrl")?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") },
                durationMs = o["dt"]?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }.orEmpty()

        val albumsRoot = fetch("/api/artist/albums/$artistId?limit=12&offset=0")
        val albums = (albumsRoot?.get("hotAlbums") as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            AlbumHit(
                id = id.toString(),
                name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = o["picUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") },
                artist = name,
                size = o["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }.orEmpty()

        YLog.i("netease", "音乐人 $name($artistId): ${songs.size} 首, ${albums.size} 张专辑")
        ArtistDetail(
            id = artistId, name = name, coverUrl = pic, alias = alias, brief = brief,
            songCount = a["musicSize"]?.jsonPrimitive?.longOrNull ?: songs.size.toLong(),
            albumCount = a["albumSize"]?.jsonPrimitive?.longOrNull ?: albums.size.toLong(),
            songs = songs, albums = albums,
        )
    }

    suspend fun albumDetail(albumId: String): AlbumDetail? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${NETEASE_HOST}/api/v1/album/$albumId")
            .header("Referer", "https://music.163.com/")
            .get()
            .build()
        val body = runCatching {
            Http.client.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    YLog.w("netease", "albumDetail HTTP ${resp.code}: ${text.take(80)}")
                    null
                } else text
            }
        }.getOrNull() ?: return@withContext null

        runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            if (root["code"]?.jsonPrimitive?.intOrNull != 200) {
                YLog.w("netease", "albumDetail code=${root["code"]}")
                return@runCatching null
            }
            val album = root["album"]?.jsonObject
            val songsArr = root["songs"]?.jsonArray ?: return@runCatching null
            val albumName = album?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
            val albumCover = album?.get("picUrl")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("http") }
            val albumArtist = album?.get("artist")?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
                ?: album?.get("artists")?.jsonArray?.joinToString(" / ") {
                    it.jsonObject["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }.orEmpty()
            val songs = songsArr.mapNotNull { el ->
                val o = el.jsonObject
                val sid = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                val artists = o["ar"]?.jsonArray?.joinToString(" / ") {
                    it.jsonObject["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }.orEmpty()
                Song(
                    id = sid.toString(),
                    sourceId = id,
                    title = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    artist = artists,
                    album = o["al"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: albumName,
                    coverUrl = o["al"]?.jsonObject?.get("picUrl")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.startsWith("http") } ?: albumCover,
                    durationMs = o["dt"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
            AlbumDetail(
                id = albumId,
                name = albumName,
                coverUrl = albumCover,
                artist = albumArtist,
                sourceId = id,
                kind = "album",
                description = album?.get("description")?.jsonPrimitive?.contentOrNull.orEmpty(),
                totalCount = songs.size.toLong(),
                songs = songs,
            )
        }.getOrNull()
    }

    companion object {
        private const val SEARCH_URL = "https://music.163.com/api/cloudsearch/pc"
        private const val NETEASE_HOST = "https://music.163.com"
        private const val PLAYER_URL = "https://interface3.music.163.com/eapi/song/enhance/player/url/v1"
        private const val PLAYER_URL_PATH = "/eapi/song/enhance/player/url/v1"
        private const val LYRIC_URL = "https://interface3.music.163.com/api/song/lyric"
    }
}
