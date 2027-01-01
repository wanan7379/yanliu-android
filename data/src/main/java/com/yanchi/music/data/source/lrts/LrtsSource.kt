package com.yanchi.music.data.source.lrts

import com.yanchi.music.core.bridge.HiddenShell

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * 懒人听书（有声书）。
 *
 * 实测 2026-12-10（登录态：CookieStore 里 `m.lrts.me` 的 TDC_itoken/token/token.sig）：
 *  - 搜索 `ajax/search?keyWord=&page=&type=0` → data.bookResult.list[]（id/name/cover/announcer），
 *    参数名是 **keyWord**（大写 W），写成 keyword 会被当成没登录。
 *  - 章节 `ajax/getBookMenu?bookId=` → 97 集，每集 sectionId / name / length / tmeId。
 *  - 当时判成「取流没有 HTTP 接口」：book 页 200KB 的 SSR HTML 里 tencentmusic/.m4a/vkey 出现 0 次，
 *    getSectionUrl / getPlayUrl / getListenUrl / getSectionInfo 全是 404。所以取流走 [LrtsWeb]：
 *    在 WebView 里打开书页 → 点第 N 集 → 劫 `vb.stream.tencentmusic.com/long/...m4a?ttl=86400000`。
 *
 * **那个判断是错的（2027-01-01 复测）**：页面自己用的接口是 `ajax/getListenPath`，
 * 参数 `entityId`（书 id）/ `entityType=1` / `resId`（=sectionId）/ `section`（集序号）/
 * `opType=0` / `quality=1`，回 `data.path` = 同一条现签 m4a（`ttl=86400000`）。
 * 于是整个源都能用配置文件表达，见 `app/src/main/assets/sources/lrts.json`——那份会在
 * [com.yanchi.music.data.source.SourceList.registerAll] 里按同 id 覆盖掉这个类。
 *
 * 这个类**保留为兜底**：外置配置读不到/解析失败时注册表里躺着的还是它，源不会直接消失。
 * 两条路并存期间改搜索字段请两边一起改，否则「删掉配置」时会退回到行为不一样的实现。
 */
class LrtsSource : HttpSource() {
    override val id = "lrts"
    override val displayName = "懒人听书"
    override val spec = SourceSpec(
        id = "lrts",
        displayName = "懒人听书",
        group = SourceSpec.GROUP_AGGREGATE,
        note = "有声书；搜索/章节走 HTTP，取流走隐藏 WebView 现签",
        login = true,
    )
    override val kinds: Set<MediaKind> = setOf(MediaKind.AUDIOBOOK)

    /**
     * 这一句不能套通用模板：懒人听书未登录时搜索直接回 485，
     * 写成「直链实时解析」会让人以为免登录可用，搜完点播才发现是空的。
     */
    override fun statusLine(state: com.yanchi.music.core.auth.AuthProbe.State): String =
        when (state) {
            com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                "有声书 · 搜索/章节 HTTP，直链网页现签"
            com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                "有声书 · 登录已过期，搜索会回 485"
            else -> "有声书 · 需登录才能搜（未登录回 485）"
        }


    /** bookId|index -> 直链（含拿到的时刻），ttl 24h 内复用，省一次 WebView */
    private val urls = HashMap<String, Pair<String, Long>>()

    private fun ua() = HiddenShell.UA_ANDROID

    private suspend fun api(path: String): JsonObject? {
        val headers = buildMap {
            put("User-Agent", ua())
            put("Referer", "https://m.lrts.me/")
            put("X-Requested-With", "XMLHttpRequest")
            put("Accept", "application/json, text/javascript, */*; q=0.01")
            CookieStore.cookieFor("m.lrts.me")?.let { put("Cookie", it) }
        }
        val body = runCatching { text("https://m.lrts.me/ajax/$path", headers, raw = true) }
            .onFailure { YLog.w("lrts", "$path 取数失败：${it.message}") }
            .getOrNull() ?: return null
        YLog.i("lrts", "$path -> ${body.length}B")
        return runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
    }

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            val kw = URLEncoder.encode(keyword, "utf-8")
            val root = api("search?keyWord=$kw&page=${page + 1}&type=0") ?: return@io emptyList()
            // 懒人把「没登录」也回成 200，只是 body 里 apiStatus=485；不单独认一下，
            // 上层只会当成「这个源什么都没搜到」
            if (root["apiStatus"]?.jsonPrimitive?.intOrNull == 485) {
                YLog.w("lrts", "搜索要登录态（apiStatus=485），先登录懒人听书再搜")
                return@io emptyList()
            }
            // apiStatus=0 但 data=null：登录态是有效的（不是 485），接口就是没给结果。
            // 实测 2026-12-26 带真实 Cookie 裸打：{"apiStatus":0,"data":null,"msg":"","status":0} 恰好 47 B，
            // page=0 / 加 size / 去掉 type 四种组合全一样 —— 缺的不是分页参数。别把这句写成「0 条」，
            // 那会让人以为是关键词没结果。
            if (root["data"] == null || root["data"] is JsonNull) {
                YLog.w(
                    "lrts",
                    "搜索 $keyword 回了空 data（apiStatus=${root["apiStatus"]?.jsonPrimitive?.contentOrNull}）" +
                        "：登录态有效但接口没给结果，不是「关键词搜不到」",
                )
                return@io emptyList()
            }
            val data = root["data"]?.jsonObject ?: return@io emptyList()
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
            val result = out.distinctBy { it.id }.take(size)
            // 一条日志就能看出「到底解析到没」：200 但 0 条，说明 body 结构变了或回了登录页
            if (result.isEmpty()) YLog.w("lrts", "搜索 $keyword -> 0 条（bookResult/albumResult/readResult 都没条目）")
            else YLog.i("lrts", "搜索 $keyword -> ${result.size} 本")
            result
        }

    /**
     * 听书栏里的「书卡」。懒人没有单独的专辑搜索接口，搜索返回的每一条本身就是一本书
     * （extra="book"），所以直接拿 search 的结果转成 AlbumHit；点进去走 [bookDetail]。
     * 未登录时 search 必然是 485 → 这里返回空，听书栏就只剩喜马拉雅/蜻蜓的卡。
     */
    override suspend fun albumCards(kind: MediaKind, keyword: String, size: Int, page: Int): List<AlbumHit> =
        if (kind == MediaKind.AUDIOBOOK) {
            search(keyword, page, size).map { s ->
                AlbumHit(
                    id = s.id,
                    name = s.title,
                    coverUrl = s.coverUrl,
                    artist = s.artist,
                    size = 0L,
                    sourceId = id,
                    kind = "audiobook",
                )
            }
        } else {
            emptyList()
        }

    /** 书 → 章节列表（进专辑页用） */
    override suspend fun albumDetail(id: String): AlbumDetail? = io {
        // 参数统一成 id：以前每个源一个名字（albumId/userId/channelId/bookId），UI 只能按 id 硬分派
        val bookId = id
        val detail = api("getBookDetail?bookId=$bookId")
            ?.let { it["data"]?.jsonObject?.get("detail")?.jsonObject }
        val menu = api("getBookMenu?bookId=$bookId") ?: return@io null
        val arr = (menu["list"] as? JsonArray) ?: return@io null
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
        val url = LrtsWeb.stream(bookId, index) ?: run {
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
