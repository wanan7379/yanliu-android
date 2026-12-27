package com.yanchi.music.data.source.netease

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.crypto.EapiCrypto
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.ArtistDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.ArtistHit
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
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
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * 网易云源。接口与参数取自 musicdl 的 NeteaseMusicClient：
 * 搜索走官方 cloudsearch/pc，直链走 interface3 的 eapi player/url/v1。
 */
class NeteaseSource : HttpSource() {
    override val id = "netease"
    override val displayName = "网易云"

    /** 不做「同歌手同源补歌」：它的搜索对同一个歌手的召回太杂（翻唱、同名都进来） */
    override val topUpByArtist = false
    override val spec = SourceSpec(
        id = "netease",
        displayName = "网易云",
        group = SourceSpec.GROUP_PLATFORM,
        note = "免登录搜索；code≠200 是风控页不是空结果",
        login = true,
    )
    override suspend fun albumCards(
        kind: MediaKind,
        keyword: String,
        size: Int,
        page: Int,
    ): List<com.yanchi.music.data.model.AlbumHit> =
        if (kind == MediaKind.AUDIO) searchAlbums(keyword, size, page) else emptyList()

    override suspend fun artistCards(
        keyword: String,
        size: Int,
        page: Int,
    ): List<com.yanchi.music.data.model.ArtistHit> = searchArtists(keyword, size, page)


    override fun supportedQualities(): List<Quality> = Quality.fallbackChain

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val form = FormBody.Builder()
                .add("s", keyword)
                .add("type", "1")
                .add("limit", size.toString())
                .add("offset", (page * size).toString())
                .build()
            val r = fetch(SEARCH_URL, mapOf("Referer" to "https://music.163.com/"), body = form)
            val body = r.body
            if (!r.ok) {
                YLog.w("netease", "search HTTP ${r.code}: ${body.take(80)}")
                throw com.yanchi.music.core.source.Fails.http(id, r.code, body)
            }
            val root = AppJson.parseToJsonElement(body).jsonObject
            val code = root["code"]?.jsonPrimitive?.intOrNull
            if (code != null && code != 200) {
                // -462 是风控验证页，不是没搜到，必须分开记；这次往上抛，界面才能说清
                YLog.w("netease", "search code=$code: ${body.take(120)}")
                throw com.yanchi.music.core.source.Fails.network("网易云 search code=$code")
            }
            val songs = root["result"]?.jsonObject?.get("songs")?.jsonArray
                ?: return@io emptyList()
            songs.mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                // 能不能播看 privilege.pl（可播码率），不看 fee：2026-12-27 实测 fee=8 的试听曲
                // `pl=320000` 能正常取到 320k，而 fee=1 且 `pl=0` 的歌全档回 code=-110、url 为空。
                // 按 fee 标「要会员」会把能放的歌标成放不了。
                val pl = o["privilege"]?.jsonObject?.get("pl")?.jsonPrimitive?.longOrNull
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
                    paid = pl != null && pl <= 0L,
                )
            }
        }

    /**
     * 取流只打**一次**，档位就按用户选的那个请求。
     *
     * 以前是 `fallbackChain` 从高到低逐档试（最多 6 次请求），理由是「高档拿不到就降档」。
     * 2026-12-27 实测这个理由不成立：**服务端自己会把超额档降到能给的最优档**——
     * 请求 `jymaster`，回包里 `level=exhigh`、`br=320000`、`url` 有值，不是空、也不是错。
     * 而真拿不到的（`pl=0` 的付费/无版权曲）是全档一起回 `code=-110`，降档试 6 次也是 6 次 -110。
     * 所以逐档循环只是把请求数乘以 6、顺手给风控多攒 strike，什么也没换来。
     *
     * 真实档位一律读回包的 `level`（缺失才按 `type`/`br` 推），**绝不拿「我请求的档」冒充「拿到的档」**。
     */
    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io { requestStream(song.id, preferred) }

    private fun requestStream(songId: String, quality: Quality): StreamInfo? {
        val requestId = Random.nextLong(20_000_000L, 30_000_000L)
        val encodeType = if (quality == Quality.DOLBY) "mp4" else "flac"
        val payload = EapiCrypto.playerPayload(songId, quality.neteaseLevel(), encodeType, requestId)
        val params = EapiCrypto.encrypt(PLAYER_URL_PATH, payload)

        val form = FormBody.Builder().add("params", params).build()
        return Http.newCall(
            PLAYER_URL,
            mapOf(
                "Cookie" to AuthHeaders.cookie(NETEASE_HOST, "os=pc; appver=; osver=; deviceId=pyncm!;"),
                "Referer" to "https://music.163.com/",
            ),
            body = form,
        ).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                YLog.w("netease", "stream HTTP ${resp.code} id=$songId ${quality.name}")
                return null
            }
            val root = AppJson.parseToJsonElement(body).jsonObject
            val first = root["data"]?.jsonArray?.firstOrNull()?.jsonObject
            if (first == null) {
                YLog.w("netease", "stream 无 data id=$songId ${quality.name}: ${body.take(100)}")
                return null
            }
            val code = first["code"]?.jsonPrimitive?.intOrNull ?: -1
            val url = first["url"]?.jsonPrimitive?.contentOrNull
            if (code != 200 || url.isNullOrBlank()) {
                // -110 = 这首歌要会员或没有版权（实测非 VIP 账号请求 pl=0 的曲目，全档一致 -110）
                YLog.w("netease", "stream 失败 id=$songId 请求=${quality.name} code=$code url=${url?.take(50)}")
                return null
            }
            val level = first["level"]?.jsonPrimitive?.contentOrNull
            val br = first["br"]?.jsonPrimitive?.longOrNull ?: 0L
            val type = first["type"]?.jsonPrimitive?.contentOrNull ?: "mp3"
            val real = NeteaseQuality.of(level, br, type, quality)
            if (real != quality) {
                // 降档是常态（非 VIP 请求无损，服务端给 320k mp3），记一条便于对账
                YLog.i(
                    "netease",
                    "stream 降档 id=$songId 请求=${quality.name} 实得=${real.name} level=$level br=$br type=$type",
                )
            }
            StreamInfo(
                url = url,
                quality = real,
                sizeBytes = first["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                format = type,
            )
        }
    }

    /**
     * 歌词：一次请求同时取原文与翻译（`lrc` / `tlyric`）。
     *
     * 网易云的翻译是**另一份完整 LRC**，时间戳与原文对齐，不是行内字段——
     * 所以这里返回两份原文，由 `LrcParser.parse(raw, translation)` 按时间戳合并。
     * 界面上一行原文、一行译文，与汽水/网易云自己的歌词页一致（不拼成一行）。
     */
    override suspend fun lyricPair(song: Song): Pair<String, String?>? = io {
        val form = FormBody.Builder()
            .add("id", song.id)
            .add("cp", "false").add("tv", "0").add("lv", "0")
            .add("rv", "0").add("kv", "0")
            .build()
        val r = fetch(LYRIC_URL, mapOf("Referer" to "https://music.163.com/"), body = form)
        val body = r.body
        if (!r.ok) {
            YLog.w("netease", "lyric HTTP ${r.code} id=${song.id}")
            return@io null
        }
        val root = AppJson.parseToJsonElement(body).jsonObject
        val code = root["code"]?.jsonPrimitive?.intOrNull
        if (code != null && code != 200) YLog.w("netease", "lyric code=$code id=${song.id}")
        val raw = root["lrc"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() } ?: return@io null
        val tr = root["tlyric"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        if (tr != null) YLog.i("netease", "歌词带翻译 id=${song.id} 原文 ${raw.length} 字 / 译文 ${tr.length} 字")
        raw to tr
    }

    override suspend fun lyric(song: Song): String? = lyricPair(song)?.first

    /** 综合页「歌手」分区：同一个 cloudsearch，type=100 */
    suspend fun searchArtists(keyword: String, limit: Int = 6, page: Int = 0): List<ArtistHit> =
        io {
            val root = postSearch(keyword, "100", limit, page * limit) ?: return@io emptyList()
            val artists = root["result"]?.jsonObject?.get("artists")?.jsonArray ?: return@io emptyList()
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
                    sourceId = this@NeteaseSource.id,
                )
            }
        }

    /** 综合页「专辑」分区：同一个 cloudsearch，type=10 */
    suspend fun searchAlbums(keyword: String, limit: Int = 6, page: Int = 0): List<AlbumHit> =
        io {
            val root = postSearch(keyword, "10", limit, page * limit) ?: return@io emptyList()
            val albums = root["result"]?.jsonObject?.get("albums")?.jsonArray ?: return@io emptyList()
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
    private fun postSearch(keyword: String, type: String, limit: Int, offset: Int = 0): JsonObject? {
        val form = FormBody.Builder()
            .add("s", keyword)
            .add("type", type)
            .add("limit", limit.toString())
            .add("offset", offset.toString())
            .build()
        return runCatching {
            Http.newCall(SEARCH_URL, mapOf("Referer" to "https://music.163.com/"), body = form).execute().use { resp ->
                val body = resp.body.string()
                if (!resp.isSuccessful) {
                    YLog.w("netease", "search type=$type HTTP ${resp.code}: ${body.take(80)}")
                    return null
                }
                val root = AppJson.parseToJsonElement(body).jsonObject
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
    override suspend fun artistDetail(artistId: String): ArtistDetail? = io {
        // 局部名原来叫 fetch，和基类新增的 suspend fetch() 撞名——非 suspend 上下文里调基类那个
        // 会编译不过，改名 load：这里本来就是「GET 一个 path 当 JsonObject」
        fun load(path: String): JsonObject? {
            val body = runCatching {
                Http.newCall("${NETEASE_HOST}$path", mapOf("Referer" to "https://music.163.com/")).execute().use { resp ->
                    if (!resp.isSuccessful) { YLog.w("netease", "artist $path HTTP ${resp.code}"); null }
                    else resp.body.string()
                }
            }.getOrNull() ?: return null
            return runCatching {
                val root = AppJson.parseToJsonElement(body).jsonObject
                if (root["code"]?.jsonPrimitive?.intOrNull != 200) {
                    YLog.w("netease", "artist $path code=${root["code"]}")
                    null
                } else root
            }.getOrNull()
        }

        val root = load("/api/v1/artist/$artistId") ?: return@io null
        val a = root["artist"]?.jsonObject ?: return@io null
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

        val albumsRoot = load("/api/artist/albums/$artistId?limit=12&offset=0")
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

    override suspend fun albumDetail(id: String): AlbumDetail? = io {
        // 参数统一成 id：以前每个源一个名字（albumId/userId/channelId/bookId），UI 只能按 id 硬分派
        val albumId = id
        val body = runCatching {
            Http.newCall("${NETEASE_HOST}/api/v1/album/$albumId", mapOf("Referer" to "https://music.163.com/")).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    YLog.w("netease", "albumDetail HTTP ${resp.code}: ${text.take(80)}")
                    null
                } else text
            }
        }.getOrNull() ?: return@io null

        runCatching {
            val root = AppJson.parseToJsonElement(body).jsonObject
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
