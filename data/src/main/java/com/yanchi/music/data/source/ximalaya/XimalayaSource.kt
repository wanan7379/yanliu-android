package com.yanchi.music.data.source.ximalaya

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.Base64
import java.util.Random
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * 喜马拉雅（musicdl 的 XimalayaMusicClient）。
 *
 * 这是音频站不是音乐站：返回的条目是小说/相声/评书的单集，但每集都有独立音频，
 * 所以按单曲接进来，界面用「听书」归类。
 *
 * 实测 2026-12-09：
 *  搜索 /revision/search?core=track&kw&page&rows&device=web -> ret:200, data.result.response.docs
 *  取流 /mobile-playpage/track/v3/baseInfo/{ms}?device=www2&trackQualityLevel=2&trackId
 *      需要 xm-sign 头；playUrlList[].url 是加密串
 *  xm-sign = "&&" + urlsafe_b64(AES-CBC(4字节hex+2字节hex+base62(ms)+"0202"+crc32(head))) + "_2"
 *  播放地址 = b64 -> SBOX_O 查表 -> XOR 末16字节iv -> XOR KEY_A(32)
 *  付费专辑解出来的链接带 duration=180，只有 3 分钟
 */
class XimalayaSource : HttpSource() {
    override val id = "ximalaya"
    override val displayName = "喜马拉雅"
    override val spec = SourceSpec(
        id = "ximalaya",
        displayName = "喜马拉雅",
        group = SourceSpec.GROUP_OTHER,
        note = "有声书 + 电台，专辑搜索单独接口",
        musicdlClient = "XimalayaMusicClient",
        probeUrl = "https://www.ximalaya.com",
        login = true,
    )
    override val kinds: Set<MediaKind> = setOf(MediaKind.AUDIOBOOK)
    override suspend fun albumCards(kind: MediaKind, keyword: String, size: Int): List<com.yanchi.music.data.model.AlbumHit> =
        if (kind == MediaKind.AUDIOBOOK) searchAlbums(keyword, size) else emptyList()


    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to Http.UA,
        "Referer" to "https://www.ximalaya.com/",
        "Accept" to "application/json, text/plain, */*",
    )

    private suspend fun get(url: String, extra: Map<String, String> = emptyMap()): String = text(
        url,
        headers() + extra + mapOf("Accept-Encoding" to "identity", "Accept-Language" to "zh-CN,zh;q=0.9"),
        raw = true,
    )

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val url = "https://www.ximalaya.com/revision/search".toHttpUrl().newBuilder()
                .addQueryParameter("core", "track")
                .addQueryParameter("kw", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .addQueryParameter("rows", size.toString())
                .addQueryParameter("spellchecker", "true")
                .addQueryParameter("condition", "relation")
                .addQueryParameter("device", "web")
                .build()
            // 拿不到 body 就抛 SourceFail（HTTP 码由 Fails.http 归一），
            // 不要再把它压成空列表 —— 那样「被墙」和「真没这本有声书」看起来一样
            val body = try {
                get(url.toString())
            } catch (e: Throwable) {
                throw com.yanchi.music.core.source.Fails.of(e)
            }
            val root = try {
                AppJson.parseToJsonElement(body).jsonObject
            } catch (e: Throwable) {
                throw com.yanchi.music.core.source.Fails.schema("喜马拉雅搜索结构变了", e)
            }
            val docs = root["data"]?.jsonObject?.get("result")?.jsonObject
                ?.get("response")?.jsonObject?.get("docs")?.jsonArray
                ?: throw com.yanchi.music.core.source.Fails.schema("喜马拉雅没有 docs 字段")
            if (docs.isEmpty()) return@io emptyList()
            docs.mapNotNull { el ->
                val o = el.jsonObject
                val tid = o.str("id") ?: return@mapNotNull null
                Song(
                    id = tid,
                    sourceId = id,
                    title = o.str("title") ?: return@mapNotNull null,
                    artist = o.str("nickname").orEmpty(),
                    album = o.str("album_title") ?: o.str("albumTitle").orEmpty(),
                    coverUrl = listOf("cover_path", "album_cover_path", "coverMiddle", "coverPath")
                        .mapNotNull { o.str(it) }
                        .firstOrNull { it.startsWith("http") || it.startsWith("//") }
                        ?.let { if (it.startsWith("//")) "https:$it" else it },
                    // 搜索接口的 duration 是秒且带小数（5967.0），longOrNull 会解析失败
                    durationMs = ((o["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000).toLong(),
                )
            }
        }


    /** 听书专辑搜索：core=album，返回的 id 就是 albumId */
    suspend fun searchAlbums(keyword: String, limit: Int = 6): List<AlbumHit> =
        io {
            val url = "https://www.ximalaya.com/revision/search".toHttpUrl().newBuilder()
                .addQueryParameter("core", "album")
                .addQueryParameter("kw", keyword)
                .addQueryParameter("page", "1")
                .addQueryParameter("rows", limit.toString())
                .addQueryParameter("device", "web")
                .addQueryParameter("spellchecker", "true")
                .addQueryParameter("condition", "relation")
                .build()
            // 拿不到 body 就抛 SourceFail（HTTP 码由 Fails.http 归一），
            // 不要再把它压成空列表 —— 那样「被墙」和「真没这本有声书」看起来一样
            val body = try {
                get(url.toString())
            } catch (e: Throwable) {
                throw com.yanchi.music.core.source.Fails.of(e)
            }
            val root = try {
                AppJson.parseToJsonElement(body).jsonObject
            } catch (e: Throwable) {
                throw com.yanchi.music.core.source.Fails.schema("喜马拉雅搜索结构变了", e)
            }
            val docs = root["data"]?.jsonObject?.get("result")?.jsonObject
                ?.get("response")?.jsonObject?.get("docs")?.jsonArray
                ?: throw com.yanchi.music.core.source.Fails.schema("喜马拉雅没有 docs 字段")
            if (docs.isEmpty()) return@io emptyList()
            docs.mapNotNull { el ->
                val o = el.jsonObject
                val aid = o.str("id") ?: return@mapNotNull null
                AlbumHit(
                    id = aid,
                    name = o.str("title") ?: return@mapNotNull null,
                    coverUrl = o.str("cover_path")?.let { if (it.startsWith("//")) "https:$it" else it },
                    artist = o.str("nickname").orEmpty(),
                    size = o["tracks"]?.jsonPrimitive?.longOrNull ?: 0L,
                    sourceId = id,
                    kind = "audiobook",
                )
            }
        }

    /**
     * 听书专辑页：GET /revision/album?albumId=。
     * 实测 2026-12-09：免登录能拿 mainInfo + tracksInfo 前 30 集（分页参数无效，
     * getTracksList 直接 401 用户未登录），所以先在页面上讲清楚「只放开前 N 集」。
     */
    override suspend fun albumDetail(id: String): AlbumDetail? = io {
        // 参数统一成 id：以前每个源一个名字（albumId/userId/channelId/bookId），UI 只能按 id 硬分派
        val albumId = id
        val url = "https://www.ximalaya.com/revision/album".toHttpUrl().newBuilder()
            .addQueryParameter("albumId", albumId)
            .build()
        val root = runCatching { AppJson.parseToJsonElement(get(url.toString())).jsonObject }.getOrNull()
            ?: return@io null
        if (root["ret"]?.jsonPrimitive?.intOrNull != 200) {
            YLog.w("ximalaya", "albumDetail ret=${root["ret"]} msg=${root["msg"]}")
            return@io null
        }
        val data = root["data"]?.jsonObject ?: return@io null
        val main = data["mainInfo"]?.jsonObject
        val info = data["tracksInfo"]?.jsonObject
        val albumTitle = main?.str("albumTitle").orEmpty()
        val cover = main?.str("cover")?.let { if (it.startsWith("//")) "https:$it" else it }
        val anchor = data["anchorInfo"]?.jsonObject?.str("anchorName").orEmpty()
        val total = info?.get("trackTotalCount")?.jsonPrimitive?.longOrNull ?: 0L
        val tracks = info?.get("tracks")?.jsonArray ?: return@io null
        val songs = tracks.mapNotNull { el ->
            val o = el.jsonObject
            val tid = o["trackId"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            Song(
                id = tid.toString(),
                sourceId = id,
                title = o.str("title").orEmpty(),
                artist = o.str("anchorName") ?: anchor,
                album = o.str("albumTitle") ?: albumTitle,
                coverUrl = o.str("albumCoverPath")?.let { if (it.startsWith("//")) "https:$it" else it } ?: cover,
                durationMs = ((o["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000).toLong(),
            )
        }
        AlbumDetail(
            id = albumId,
            name = albumTitle,
            coverUrl = cover,
            artist = anchor,
            sourceId = id,
            kind = "audiobook",
            description = main?.str("shortIntro") ?: main?.str("richIntro").orEmpty(),
            totalCount = total,
            songs = songs,
            note = if (total > songs.size) "共 $total 集，免登录只放开前 ${songs.size} 集；登录喜马拉雅后翻页才会全" else "",
        )
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io {
            // 先走 m 站的 tracks/{id}.json：免费内容直接给完整直链，不需要登录也不需要 xm-sign。
            // 付费内容这里 play_path 为 null，再落到官方 baseInfo（只给 180 秒试听）。
            runCatching { freeStream(song.id) }.getOrNull()?.let { return@io it }

            val ms = System.currentTimeMillis()
            val url = "https://www.ximalaya.com/mobile-playpage/track/v3/baseInfo/$ms".toHttpUrl().newBuilder()
                .addQueryParameter("device", "www2")
                .addQueryParameter("trackQualityLevel", "2")
                .addQueryParameter("trackId", song.id)
                .build()
            val signText = xmSign(ms)
            val text = runCatching {
                get(
                    url.toString(),
                    mapOf(
                        "User-Agent" to "ting_6.7.9(GM1900,Android29)",
                        "Referer" to "https://www.ximalaya.com/sound/${song.id}",
                        "xm-sign" to signText,
                    ),
                )
            }.onFailure { YLog.w("stream", "ximalaya 请求失败 ${song.id}", it) }.getOrNull()
                ?: return@io null
            val root = runCatching { AppJson.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: return@io null
            val ret = root["ret"]?.jsonPrimitive?.contentOrNull
            val list = root["trackInfo"]?.jsonObject?.get("playUrlList")?.jsonArray
            if (list == null) {
                val msg = root["msg"]?.jsonPrimitive?.contentOrNull
                YLog.w("stream", "ximalaya ret=$ret msg=$msg 无 playUrlList")
                // ret=50「未登陆」：这条专辑的音频要带账号 Cookie 才给，报错要能说到点子上
                if (ret == "50" || msg?.contains("登陆") == true || msg?.contains("登录") == true) {
                    throw IOException("need-login: 喜马拉雅")
                }
                return@io null
            }
            // 128KMP3 在前；M4A/MP3_64 也能放，但优先质量最好的
            val ordered = list.sortedBy { el -> if (el.jsonObject.str("type") == "128KMP3") 0 else 1 }
            for (el in ordered) {
                val o = el.jsonObject
                val enc = o.str("url") ?: continue
                val decoded = decryptPlayUrl(enc).takeIf { it.startsWith("http") } ?: continue
                return@io StreamInfo(
                    url = decoded,
                    quality = Quality.STANDARD,
                    sizeBytes = o.str("fileSize")?.toDoubleOrNull()?.toLong() ?: 0L,
                    format = "mp3",
                    headers = mapOf(
                        "User-Agent" to Http.UA,
                        "Referer" to "https://www.ximalaya.com/",
                    ),
                )
            }
            YLog.w("stream", "ximalaya 解密后没有可用地址 ${song.id}")
            null
        }

    /** m 站单集详情：无需登录，免费单集直接返回 aod.xmcdn 完整直链 */
    private suspend fun freeStream(trackId: String): StreamInfo? {
        val url = "https://m.ximalaya.com/tracks/$trackId.json"
        val text = runCatching {
            get(
                url,
                mapOf(
                    "User-Agent" to Http.UA,
                    "Referer" to "https://m.ximalaya.com/sound/$trackId",
                ),
            )
        }.getOrNull() ?: return null
        val root = runCatching { AppJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val link = listOf("play_path_64", "play_path_32", "play_path")
            .mapNotNull { root.str(it) }
            .firstOrNull { it.startsWith("http") } ?: return null
        return StreamInfo(
            url = link,
            quality = Quality.STANDARD,
            sizeBytes = root.str("file_size")?.toDoubleOrNull()?.toLong() ?: 0L,
            format = "mp3",
            headers = mapOf(
                "User-Agent" to Http.UA,
                "Referer" to "https://www.ximalaya.com/",
            ),
        )
    }

    override suspend fun lyric(song: Song): String? = null

    /** 源码 getxmsign 的逐字节复刻 */
    private fun xmSign(ts: Long): String {
        val rnd = Random()
        val h4 = (1..4).joinToString("") { "%02x".format(rnd.nextInt(256)) }
        val h2 = (1..2).joinToString("") { "%02x".format(rnd.nextInt(256)) }
        val head = h4 + h2 + base62(ts) + "0202"
        val crc = CRC32().let { it.update(head.toByteArray()); "%08x".format(it.value) }
        val raw = (head + crc).toByteArray()
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        val key = SecretKeySpec(SIGN_KEY.toByteArray(), "AES")
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(SIGN_KEY.toByteArray()))
        val sid = Base64.getUrlEncoder().withoutPadding().encodeToString(cipher.doFinal(raw))
        return "&&${sid}_2"
    }

    private fun base62(num: Long): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        var n = num
        var out = ""
        while (n > 0) {
            out = chars[(n % 62).toInt()] + out
            n /= 62
        }
        return out.padStart(8, '0')
    }

    /** 源码 decryptplayurl：SBOX 查表 -> XOR iv -> XOR KEY_A */
    private fun decryptPlayUrl(encrypted: String): String {
        if (encrypted.isBlank()) return ""
        return runCatching {
            val s = encrypted.replace('_', '/').replace('-', '+')
            val fixed = s + "=".repeat((4 - s.length % 4) % 4)
            val bytes = Base64.getDecoder().decode(fixed)
            if (bytes.size < 16) return encrypted
            val body = bytes.copyOfRange(0, bytes.size - 16)
            val iv = bytes.copyOfRange(bytes.size - 16, bytes.size)
            val out = ByteArray(body.size)
            for (i in body.indices) {
                var v = SBOX_O[body[i].toInt() and 0xFF]
                v = v xor (iv[i % 16].toInt() and 0xFF)
                v = v xor KEY_A[i % 32]
                out[i] = v.toByte()
            }
            String(out, Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    companion object {
        private const val SIGN_KEY = "y3hbnr8d4s2ztjbc"

        private val KEY_A = intArrayOf(
            204, 53, 135, 197, 39, 73, 58, 160, 79, 24, 12, 83, 180, 250, 101, 60,
            206, 30, 10, 227, 36, 95, 161, 16, 135, 150, 235, 116, 242, 116, 165, 171,
        )

        private val SBOX_O = intArrayOf(
            183, 174, 108, 16, 131, 159, 250, 5, 239, 110, 193, 202, 153, 137, 251, 176,
            119, 150, 47, 204, 97, 237, 1, 71, 177, 42, 88, 218, 166, 82, 87, 94,
            14, 195, 69, 127, 215, 240, 225, 197, 238, 142, 123, 44, 219, 50, 190, 29,
            181, 186, 169, 98, 139, 185, 152, 13, 141, 76, 6, 157, 200, 132, 182, 49,
            20, 116, 136, 43, 155, 194, 101, 231, 162, 242, 151, 213, 53, 60, 26, 134,
            211, 56, 28, 223, 107, 161, 199, 15, 229, 61, 96, 41, 66, 158, 254, 21,
            165, 253, 103, 89, 3, 168, 40, 246, 81, 95, 58, 31, 172, 78, 99, 45,
            148, 187, 222, 124, 55, 203, 235, 64, 68, 149, 180, 35, 113, 207, 118, 111,
            91, 38, 247, 214, 7, 212, 209, 189, 241, 18, 115, 173, 25, 236, 121, 249,
            75, 57, 216, 10, 175, 112, 234, 164, 70, 206, 198, 255, 140, 230, 12, 32,
            83, 46, 245, 0, 62, 227, 72, 191, 156, 138, 248, 114, 220, 90, 84, 170,
            128, 19, 24, 122, 146, 80, 39, 37, 8, 34, 22, 11, 93, 130, 63, 154,
            244, 160, 144, 79, 23, 133, 92, 54, 102, 210, 65, 67, 27, 196, 201, 106,
            143, 52, 74, 100, 217, 179, 48, 233, 126, 117, 184, 226, 85, 171, 167, 86,
            2, 147, 17, 135, 228, 252, 105, 30, 192, 129, 178, 120, 36, 145, 51, 163,
            77, 205, 73, 4, 188, 125, 232, 33, 243, 109, 224, 104, 208, 221, 59, 9,
        )
    }
}
