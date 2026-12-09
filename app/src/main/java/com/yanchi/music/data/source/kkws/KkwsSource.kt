package com.yanchi.music.data.source.kkws

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.quark.QuarkClient
import com.yanchi.music.core.quark.QuarkStaging
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

/**
 * kkws（开开无损音乐）：夸克系 8 个站里第一个接通的。
 *
 * 链路（2026-12-09 用真 Cookie 全段验证）：
 *  搜索  GET https://www.kkws.cc/search.html?key=&page=  解析 ul.listbox > li /
 *        h2 a[href="/detail/<hex>"]（标题带「免费下载」「[FLAC/MP3]」「-41.4M」）
 *  详情  GET https://www.kkws.cc/detail/<hex>  取 div.downbox a[onclick^="openModel"]
 *        openModel('<id>','名字|格式','<加密串>','格式','<分类>')
 *  解密  GET https://www.kkws.cc/getdown?url=<加密串>&j=1&id=&title=  → data.decrypted_url（pan.quark.cn 分享链接）
 *  取流  交给 [QuarkStaging]：转存进「砚听音乐」目录 → 直链（直链要带夸克 Cookie）
 *
 * 注意：搜索只取列表，不做转存；点播放时才转存一首，播一首目录里就只留一首。
 */
class KkwsSource : MusicSource {

    override val id = "kkws"
    override val displayName = "kkws"

    private val json = Json { ignoreUnknownKeys = true }

    private fun headers(): Map<String, String> = mapOf(
        // 原仓库 kkws 用的是 Chrome/142，照抄，不用项目通用的那串
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36",
        "Referer" to "https://www.kkws.cc/",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    )

    private fun getHtml(url: String): String {
        val req = Request.Builder().url(url).apply {
            headers().forEach { (k, v) -> header(k, v) }
            header("Accept-Language", "zh-CN,zh;q=0.9")
        }.build()
        Http.rawClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    override suspend fun lyric(song: Song): String? = null

    override fun supportedQualities(): List<Quality> = listOf(Quality.LOSSLESS, Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        withContext(Dispatchers.IO) {
            val url = "https://www.kkws.cc/search.html".toHttpUrl().newBuilder()
                .addQueryParameter("key", keyword)
                .addQueryParameter("page", (page + 1).toString())
                .build()
            val html = runCatching { getHtml(url.toString()) }.getOrElse {
                YLog.w("kkws", "搜索失败: ${it.message}")
                return@withContext emptyList()
            }
            parseList(html).take(size)
        }

    /** 解析搜索结果 ul.listbox 下的每个 li */
    private fun parseList(html: String): List<Song> {
        val result = mutableListOf<Song>()
        val liRegex = Regex("<li[^>]*>(.*?)</li>", setOf(RegexOption.DOT_MATCHES_ALL))
        val idRegex = Regex("href=\"/detail/([0-9a-zA-Z]+)\"")
        val titleRegex = Regex("title=\"([^\"]+)\"")
        val fmtRegex = Regex("\\[([A-Za-z0-9/]+)]")
        val sizeRegex = Regex("-\\s*([0-9.]+\\s*[KMG])", RegexOption.IGNORE_CASE)
        val singerRegex = Regex("演唱：([^<]+)")

        for (m in liRegex.findAll(html)) {
            val block = m.groupValues[1]
            if (!block.contains("/detail/")) continue
            val id = idRegex.find(block)?.groupValues?.get(1) ?: continue
            var title = titleRegex.find(block)?.groupValues?.get(1)?.trim().orEmpty()
            if (title.isBlank()) {
                // 没有 title 属性就退回取 a 标签文字
                title = Regex("<h2><a[^>]*>(.*?)</a></h2>", RegexOption.DOT_MATCHES_ALL)
                    .find(block)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), " ")
                    ?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            }
            title = title.replace("免费下载", "").trim()
            if (title.isBlank()) continue
            val fmt = fmtRegex.find(block)?.groupValues?.get(1)
                ?: Regex("[A-Z]{2,4}").find(title)?.value.orEmpty()
            val size = sizeRegex.find(block)?.groupValues?.get(1)?.replace(" ", "")
            val singer = singerRegex.find(block)?.groupValues?.get(1)?.trim()
                ?.replace("&amp;", "&")
                ?.replace(Regex("\\s+"), " ")
                .orEmpty()
            result += Song(
                id = id,
                sourceId = id,
                title = title,
                artist = singer,
                album = listOfNotNull(fmt.takeIf { it.isNotBlank() }, size).joinToString(" · "),
                coverUrl = null,
                durationMs = 0L,
            )
        }
        if (result.isEmpty()) YLog.w("kkws", "这次搜索没有解析到条目（页面可能无结果）")
        return result
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        withContext(Dispatchers.IO) {
            if (QuarkClient.cookie().isNullOrBlank()) {
                YLog.w("kkws", "没登录夸克，${song.title} 无法转存取流")
                throw SourceNeedLogin("need-login: kkws 的曲目要先登录夸克网盘才能转存播放")
            }
            val detailUrl = "https://www.kkws.cc/detail/${song.id}"
            val html = runCatching { getHtml(detailUrl) }.getOrElse {
                YLog.w("kkws", "详情页失败: ${it.message}")
                return@withContext null
            }
            val links = parseQuarkLinks(html)
            if (links.isEmpty()) {
                YLog.w("kkws", "详情页没有夸克链接: ${song.title}")
                return@withContext null
            }
            // 按格式质量从高到低尝试，第一个转存成功的就用
            for (link in links.sortedByDescending { qualityRank(it.slots[3]) }) {
                val decrypted = decrypt(link) ?: continue
                val staged = QuarkStaging.stage(decrypted) ?: continue
                val quality = when {
                    link.slots[3].contains("FLAC", true) || link.slots[3].contains("WAV", true) -> Quality.LOSSLESS
                    link.slots[3].contains("MP3", true) -> Quality.HIGH
                    else -> Quality.EXHIGH
                }
                val format = link.slots[3].ifBlank {
                    staged.fileName.substringAfterLast('.', "mp3").lowercase()
                }
                YLog.i("kkws", "取流成功 ${song.title} [$format] ${staged.fileName}")
                return@withContext StreamInfo(
                    url = staged.downloadUrl,
                    quality = quality,
                    sizeBytes = 0L,
                    format = format.lowercase(),
                    headers = QuarkStaging.playHeaders().orEmpty(),
                )
            }
            null
        }

    private data class OpenModel(val slots: List<String>)

    /** 详情页里所有 openModel('...','...','...','...','...')，取前四段：id / 名字|格式 / 加密串 / 格式 */
    private fun parseQuarkLinks(html: String): List<OpenModel> {
        val out = mutableListOf<OpenModel>()
        val re = Regex("openModel\\(([^)]*)\\)")
        for (m in re.findAll(html)) {
            val inner = m.groupValues[1]
            val slots = Regex("'([^']*)'").findAll(inner).map { it.groupValues[1] }.toList()
            if (slots.size < 4) continue
            if (slots[2].isBlank()) continue
            out += OpenModel(slots)
        }
        return out
    }

    /** getdown 解密：返回 pan.quark.cn 分享链接 */
    private fun decrypt(link: OpenModel): String? {
        val url = "https://www.kkws.cc/getdown".toHttpUrl().newBuilder()
            .addQueryParameter("url", link.slots[2])
            .addQueryParameter("j", "1")
            .addQueryParameter("id", link.slots[0])
            .addQueryParameter("title", link.slots[1])
            .build()
        val text = runCatching { getHtml(url.toString()) }.getOrElse {
            YLog.w("kkws", "解密失败: ${it.message}")
            return null
        }
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val decrypted = root["data"]?.jsonObject?.get("decrypted_url")?.jsonPrimitive?.contentOrNull
        if (decrypted.isNullOrBlank() || !decrypted.contains("pan.quark.cn")) {
            YLog.w("kkws", "解密结果不是夸克链接: ${text.take(80)}")
            return null
        }
        return decrypted
    }

    private fun qualityRank(fmt: String): Int = when {
        fmt.equals("DSD", true) || fmt.equals("DSF", true) || fmt.equals("DFF", true) -> 100
        fmt.equals("WAV", true) || fmt.equals("AIFF", true) -> 95
        fmt.equals("FLAC", true) || fmt.equals("ALAC", true) -> 90
        fmt.equals("APE", true) || fmt.equals("WV", true) -> 88
        fmt.equals("OPUS", true) -> 70
        fmt.equals("AAC", true) || fmt.equals("M4A", true) -> 65
        fmt.equals("MP3", true) -> 50
        else -> 40
    }

    /** 取流需要先登录夸克：让上层显示 NEED_LOGIN，而不是「解析不出来」 */
    class SourceNeedLogin(message: String) : IOException(message)
}
