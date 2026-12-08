package com.yanchi.music.data.source.netease

import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.crypto.EapiCrypto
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

    companion object {
        private const val SEARCH_URL = "https://music.163.com/api/cloudsearch/pc"
        private const val NETEASE_HOST = "https://music.163.com"
        private const val PLAYER_URL = "https://interface3.music.163.com/eapi/song/enhance/player/url/v1"
        private const val PLAYER_URL_PATH = "/eapi/song/enhance/player/url/v1"
        private const val LYRIC_URL = "https://interface3.music.163.com/api/song/lyric"
    }
}
