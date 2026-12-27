package com.yanchi.music.data.source.decl

import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.bridge.HiddenWeb
import com.yanchi.music.core.bridge.WebIdentity
import com.yanchi.music.core.crypto.MiguCrypto
import com.yanchi.music.core.crypto.WbiSign
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.ChartBrief
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.HttpSource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 用一份 [SourceConfig] 跑起来的通用源。它不知道酷我和 xmfwav 有什么区别，
 * 只知道「取一页、切成一堆 row、按规则取值」。
 *
 * 三种 row 来源对应三种站点形态：
 * - [Row.Json]  JSON 数组里的一个元素
 * - [Row.Regex] 整页正则的一个 match（老站点基本都是这个）
 * - [Row.Dom]   jsoup 选中的一个元素
 *
 * 三件事它必须自己扛，配置表达不了的：
 * 1) **变量**：`${page}` `${page1}` `${offset}` `${keyword}` `${songId}` `${extra}`，
 *    外加 `vars` 里声明的 `md5uuid` / `uuid` / `rand:a-b`。
 * 2) **音质降级链**：按 [Quality.rank] 跳过比偏好更高的档，再一档一档往下试。
 * 3) **失败分层**：仍走 [Fails]，和手写源落进同一套 UI 文案。
 *
 * 变量缺失直接抛 [FailKind.Schema]——宁可让配置错误在日志里立刻现形，
 * 也不发一个 `${br}` 还留在 URL 里的畸形请求。
 */
class DeclarativeSource(private val cfg: SourceConfig) : HttpSource() {

    override val id = cfg.id
    override val displayName = cfg.displayName
    override val spec = cfg.spec()

    /** 这个源要借哪个源的登录态（夸克分享站是 `"quark"`）；null = 自己站内账号，或真的免登录 */
    override val loginViaSource: String? get() = cfg.requiresLogin
    override val kinds = cfg.kinds

    override fun supportedQualities(): List<Quality> = cfg.qualities


    // ---------------- 查询委托（实现全在 DeclQuery） ----------------
    //
    // 这一段原来在本文件里（约 180 行）：搜索（退避 / 空结果码 / 首词重搜 / 补搜合并）、
    // 歌词两步走、补时长。现在归 `DeclQuery`。

    private val query: DeclQuery by lazy { DeclQuery(cfg, id, v, net) }

    private val artist: DeclArtist by lazy { DeclArtist(cfg, id, v, net) }

    /** 配置里写了 `artist` 段才有这一页；没写就返回 null，让 UI 去问下一个源 */
    override suspend fun artistDetail(artistId: String): com.yanchi.music.data.model.ArtistDetail? =
        io { artist.artistDetail(artistId) }

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io { query.search(keyword, page, size) }

    /** 配置里写了几个 `charts` 就有几个榜；没写就是没有 */
    override suspend fun charts(): List<ChartBrief> =
        cfg.charts.map { ChartBrief(id = it.id, name = it.name, sourceId = cfg.id) }

    override suspend fun chartSongs(chartId: String, limit: Int): List<Song> {
        val chart = cfg.charts.firstOrNull { it.id == chartId } ?: return emptyList()
        // 榜单不需要关键词，`${size}` 交给配置里的 params（酷狗 pagesize、QQ num 都用它）
        val songs = io { query.searchWith(chart.search, keyword = "", page = 0, size = limit) }
        // 混队列时按 sourceId 分派取流，归属必须写成本源，否则会串源取流
        val owned = songs.map { if (it.sourceId == cfg.id) it else it.copy(sourceId = cfg.id) }
        YLog.i("decl", "${cfg.id} 榜 ${chart.name} -> ${owned.size} 首")
        return owned
    }

    override suspend fun enrichDuration(song: Song): Long? = io { query.enrichDuration(song) }

    override suspend fun lyric(song: Song): String? = io { query.lyric(song) }

    // ---------------- 多类型内容委托（实现全在 DeclAlbum） ----------------
    //
    // 这一段原来在本文件里（约 150 行）：卡片、换一批热词、展开详情、跨接口容器信息。
    // 现在归 `DeclAlbum`——它和搜索共用取值管道，但出口是 AlbumHit / AlbumDetail，不是 Song。

    private val album: DeclAlbum by lazy { DeclAlbum(cfg, id, v, net) }

    override suspend fun albumCards(kind: MediaKind, keyword: String, size: Int, page: Int): List<AlbumHit> =
        io { album.albumCards(kind, keyword, size, page) }

    override suspend fun albumFeed(kind: MediaKind, page: Int, size: Int): List<AlbumHit> =
        io { album.albumFeed(kind, page, size) }

    override suspend fun albumDetail(albumId: String): AlbumDetail? = io { album.albumDetail(albumId) }




    // ---------------- 取流委托（实现全在 DeclStream） ----------------
    //
    // 这一段原来在本文件里（约 400 行）：直播 / prepare / flow / direct / follow / tiers 六条路，
    // 加探活、播放头、真实音质判定。现在归 `DeclStream`。

    private val stream: DeclStream by lazy { DeclStream(cfg, id, v, net) }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = io {
        stream.resolve(song, preferred)
    }

    // ---------------- 请求层委托（实现全在 DeclNet） ----------------
    //
    // 这一段原来在本文件里（约 265 行）：签名拼装、登录态注入、via 三路降级、解密、body 编码。
    // 现在归 `DeclNet`，它只吃四个闭包：源 id、解密方式、boot Cookie、boot 头——
    // 都是「联网之后才有值」的，所以传的是取值函数，不是值。

    private val net: DeclNet by lazy {
        DeclNet(id, cfg.decode, cfg.encode, { v.cookie }, { v.headers })
    }

    private suspend fun fetchWith(
        c: okhttp3.OkHttpClient,
        url: String,
        headers: Map<String, String>,
        body: RequestBody?,
    ): Resp = net.fetchWith(c, url, headers, body)

    private suspend fun fetchWithRetry(s: SearchConfig, ctx: Map<String, String>): String =
        net.fetchWithRetry(s, ctx)

    private suspend fun call(
        urlTpl: String,
        method: String,
        params: Map<String, String>,
        headers: Map<String, String>,
        raw: Boolean,
        ctx: Map<String, String>,
        probe: Boolean = false,
        sign: SignSpec? = null,
        body: Map<String, String> = emptyMap(),
        contentType: String? = null,
        bodyJson: String? = null,
        client: okhttp3.OkHttpClient? = null,
        withCookie: Boolean = true,
    ): String = net.call(
        urlTpl, method, params, headers, raw, ctx, probe, sign, body, contentType, bodyJson,
        client, withCookie,
    )

    private suspend fun callRaw(
        urlTpl: String,
        method: String,
        params: Map<String, String>,
        headers: Map<String, String>,
        raw: Boolean,
        ctx: Map<String, String>,
        sign: SignSpec? = null,
        body: Map<String, String> = emptyMap(),
        contentType: String? = null,
        bodyJson: String? = null,
        client: okhttp3.OkHttpClient? = null,
        via: ViaSpec? = null,
        identityCookie: String? = null,
        identityUa: String? = null,
        withCookie: Boolean = true,
    ): Resp = net.callRaw(
        urlTpl, method, params, headers, raw, ctx, sign, body, contentType, bodyJson,
        client, via, identityCookie, identityUa, withCookie,
    )

    // ---------------- 变量与引导（实现全在 DeclVars） ----------------
    //
    // 这一段原来在本文件里（约 120 行）：vars / stable / cookieVarOf / generate / songVars /
    // extraVars，加上 `boot` 引导。现在归 `DeclVars`。
    //
    // 传导的是**取值函数**不是值：`boot` 跑完才有 Cookie，`stable` 是 lazy，`cookieVars` 每次现读。

    private val v: DeclVars by lazy {
        DeclVars(cfg, id) { st, ctx ->
            call(
                st.url, st.method, st.params, st.headers, st.raw, ctx,
                sign = st.sign, body = st.body, contentType = st.contentType,
            )
        }
    }

    private suspend fun ensureBoot() = v.ensure()

    private fun vars(): Map<String, String> = v.vars()

    private fun cookieVarOf(rule: CookieVar): String = v.cookieVarOf(rule)

    private fun generate(spec: String): String = v.generate(spec)

    private fun songVars(song: Song): Map<String, String> = v.songVars(song)

    private fun extraVars(extra: String): Map<String, String> = v.extraVars(extra)




    /**
     * 日志模块名带上源 id：以前所有声明式源共用 `decl`，真机日志里
     * 「哪一段是哪个源」只能靠正文里的 id 猜；单测里还会被辅助函数套错 tag。
     */
    private val LOG: String get() = "decl/$id"

    // ---------------- 取值层委托（实现全在 DeclText） ----------------
    //
    // 这一层以前全在本文件里（约 480 行），现在归 `DeclText`：纯函数、无状态、无网络，
    // 能被 JVM 单测直接打。这里每行都只是一次转调，签名和语义与拆之前完全一致。

    private typealias Row = DeclText.Row

    private fun rowsIn(body: String, s: SearchConfig): List<Row> = DeclText.rowsIn(body, s, id)

    private fun filterRows(rows: List<Row>, s: SearchConfig): List<Row> = DeclText.filterRows(rows, s, id)

    private fun regexRows(body: String, s: SearchConfig): List<Row> = DeclText.regexRows(body, s, id)

    private fun fieldOf(row: Row, s: SearchConfig, key: String): String? = DeclText.fieldOf(row, s, key, id)

    private fun mapSong(row: Row, s: SearchConfig, ctx: Map<String, String> = emptyMap()): Song? =
        DeclText.mapSong(row, s, id, ctx)

    private fun rawOf(row: Row, r: FieldRule): String? = DeclText.rawOf(row, r)

    private fun jsonValue(el: JsonElement, r: FieldRule): String? = DeclText.jsonValue(el, r)

    private fun clean(raw: String, r: FieldRule): String? = DeclText.clean(raw, r, id)

    private fun polish(raw: String, r: FieldRule): String? = DeclText.polish(raw, r, id)

    private fun extractFrom(body: String, r: FieldRule): String? = DeclText.extractFrom(body, r, id)

    private fun decodeField(raw: String, decode: String): String? = DeclText.decodeField(raw, decode, id)

    private fun toMillis(v: String, unit: String?): Long = DeclText.toMillis(v, unit)

    private fun mmss(v: String): Long = DeclText.mmss(v)

    private fun selectText(html: String, selectors: String): String? = DeclText.selectText(html, selectors)

    private fun fill(tpl: String, ctx: Map<String, String>): String = DeclText.fill(tpl, ctx, id)

    private fun fillSoft(tpl: String, ctx: Map<String, String>): String = DeclText.fillSoft(tpl, ctx, id)

    private fun md5(s: String): String = DeclText.md5(s)
}
