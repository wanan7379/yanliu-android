package com.yanchi.music.data.source.qingting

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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import com.yanchi.music.core.source.Fails
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.source.SourceSpec

/**
 * 蜻蜓FM（0.13.27 接入）。原来是「接口要 qingting_id + access_token，未登录用不了」，
 * 实测 2026-12-10 免登录三条链路全通：
 *
 *  搜索  GET https://webapi.qingting.fm/api/mobile/search/keyword/<关键词>
 *        → {"all":{"total":1487,"data":[...]},
 *           "channels":{...},"programs":{...},"podcasters":{...},"live":{...}}
 *        节目项 type=program_ondemand，带 parent_id（=频道/专辑 id），没有时长字段。
 *  取流  GET https://webapi.qingting.fm/api/mobile/channels/<ch>/programs/<pid>
 *        → programInfo.{title, duration(秒), saleStatus("free"), audioUrl}
 *        audioUrl = https://audio.qtfm.cn/audiostream/redirect/<ch>/<pid>?device_id=MOBILESITE&t=..&sign=..
 *        实测 302 到 https://vohwod-client-sign.qtfm.cn/m4a/xxx.m4a，Range 返回 206 audio/mpeg，能播。
 *
 * 频道（专辑）卡也能做：频道详情走 channels/<ch>，节目列表走 player/channels/<ch>/pages/<n>（每页 30 集），
 * 所以搜索页的频道卡点进去有完整曲目列表。
 */
class QingtingSource : HttpSource() {

    override val id = "qingting"
    override val displayName = "蜻蜓FM"
    override val spec = SourceSpec(
        id = "qingting",
        displayName = "蜻蜓FM",
        group = SourceSpec.GROUP_OTHER,
        note = "电台/听书；分类接口是空壳，只接能用的那几条",
        musicdlClient = "QingtingMusicClient",
        probeUrl = "https://www.qingting.fm",
        login = true,
    )
    override val kinds: Set<MediaKind> = setOf(MediaKind.AUDIOBOOK, MediaKind.RADIO)
    override suspend fun albumCards(kind: MediaKind, keyword: String, size: Int): List<com.yanchi.music.data.model.AlbumHit> =
        if (kind == MediaKind.AUDIOBOOK || kind == MediaKind.RADIO) searchChannels(keyword, size) else emptyList()


    private val ua =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/142.0.0.0 Mobile Safari/537.36"

    private suspend fun get(url: String): String = text(
        url,
        mapOf(
            "User-Agent" to ua,
            "Referer" to "https://www.qingting.fm/",
            "Accept" to "application/json, text/plain, */*",
        ),
        raw = true,
    )

    override fun supportedQualities(): List<Quality> = listOf(Quality.HIGH, Quality.STANDARD)

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        io {
            // 站点搜索一次给 20 条混排，没有可用的分页参数，翻页就重复了，所以只看第一页
            val url = "https://webapi.qingting.fm/api/mobile/search/keyword/"
                .toHttpUrl().newBuilder()
                .addPathSegment(keyword)
                .build().toString()
            // 同喜马拉雅：请求失败要把原因带上去，别只打一行日志再返回空
            val body = try {
                get(url)
            } catch (e: Throwable) {
                YLog.w(id, "搜索失败 $keyword: ${e.message}")
                throw com.yanchi.music.core.source.Fails.of(e)
            }
            val arr = try {
                AppJson.parseToJsonElement(body).jsonObject["all"]?.jsonObject?.get("data")?.jsonArray
                    ?: throw com.yanchi.music.core.source.Fails.schema("蜻蜓搜索返回里没有 all.data")
            } catch (e: com.yanchi.music.core.source.SourceFail) {
                throw e
            } catch (e: Throwable) {
                throw com.yanchi.music.core.source.Fails.schema("蜻蜓搜索 JSON 解析失败", e)
            }
            if (arr.isEmpty()) return@io emptyList()

            val songs = arr.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                .filter { it["type"]?.jsonPrimitive?.contentOrNull.orEmpty().startsWith("program") }
                .mapNotNull { o ->
                    val pid = o["id_str"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val ch = o["parent_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    Song(
                        id = pid,
                        sourceId = id,
                        title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                        // 搜索结果不直接给主播名，description 是「来自专辑《xxx》」
                        artist = o["description"]?.jsonPrimitive?.contentOrNull
                            ?.removePrefix("来自专辑")?.trim()?.trim('《', '》').orEmpty()
                            .ifBlank { "蜻蜓FM" },
                        album = "",
                        coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull
                            ?.substringBefore("!")?.replace("http://", "https://"),
                        durationMs = 0L,
                        extra = "$ch|$pid",
                    )
                }
                .filter { it.title.isNotBlank() }
                .take(size)
            YLog.i(id, "搜索 $keyword -> ${songs.size} 条节目（第一页）")
            songs
        }

    /** 现解析音频地址；同时返回时长给列表补 */
    private suspend fun fetchProgram(song: Song): kotlinx.serialization.json.JsonObject? {
        val ch = song.extra.substringBefore('|')
        val pid = song.extra.substringAfter('|', song.id)
        if (ch.isBlank() || pid.isBlank()) return null
        val body = runCatching {
            get("https://webapi.qingting.fm/api/mobile/channels/$ch/programs/$pid")
        }.getOrElse {
            YLog.w(id, "节目详情失败 ${song.title}: ${it.message}")
            return null
        }
        return runCatching {
            AppJson.parseToJsonElement(body).jsonObject["programInfo"]?.jsonObject
        }.getOrNull()
    }

    override suspend fun enrichDuration(song: Song): Long? = io {
        val info = fetchProgram(song) ?: return@io null
        val sec = info["duration"]?.jsonPrimitive?.intOrNull ?: return@io null
        sec.toLong() * 1000L
    }

    /**
     * 搜索里的频道（= 蜻蜓的「专辑」）卡。
     *
     * search/keyword 返回的 `channels.data` 就是频道项：{id, title, podcaster, cover, description, playcount}，
     * 免登录直接可用，不需要额外请求。
     */
    /** 听书的子分类：id 全部来自首页 sections 的真实分类（小说/儿童故事/文化/情感故事/教育/历史/脱口秀/评书） */
    companion object {
        val BOOK_CATS = listOf(
            "小说" to "521",
            "儿童故事" to "1599",
            "文化" to "3613",
            "情感故事" to "529",
            "教育" to "537",
            "历史" to "531",
            "脱口秀" to "3251",
            "评书" to "3496",
        )
    }

    /**
     * 听书子分类的完整内容。
     *
     * 实测 2026-12-10：`GET https://webapi.qingting.fm/api/mobile/categories/new/<catId>?sex=female`
     * → {banner, recommend:[10 个模块]}，每个模块 data = {title:"今日必听"/"更多小说"…, layout, data:[6 条或 200 条]}
     * 每条：{title, recWords, imgUrl, playCnt, programCnt, link:{type:"Channel", content:"424082"}}，
     * link.content 就是频道 id，可直接进频道详情。
     * 体积不小（小说分类 181KB），所以按需拉：切到哪个子分类才请求哪个。
     */
    suspend fun categoryContent(catId: String, sex: String = "female"): List<Pair<String, List<AlbumHit>>> =
        io {
            val body = runCatching {
                get("https://webapi.qingting.fm/api/mobile/categories/new/$catId?sex=$sex")
            }.getOrElse {
                YLog.w(id, "分类内容拉取失败 $catId: ${it.message}")
                return@io emptyList()
            }
            val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return@io emptyList()
            val rec = root["recommend"] as? JsonArray ?: return@io emptyList()
            rec.mapNotNull { it as? JsonObject }.mapNotNull { m ->
                val data = m["data"] as? JsonObject ?: return@mapNotNull null
                val title = data["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val items = (data["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                    ?.mapNotNull { it.toCatChannel() }.orEmpty()
                if (items.isEmpty()) null else title to items
            }.also { YLog.i(id, "分类内容 $catId -> ${it.size} 组，共 ${it.sumOf { p -> p.second.size }} 条") }
        }

    private fun JsonObject.toCatChannel(): AlbumHit? {
        val ch = ((this["link"] as? JsonObject)?.get("content")?.jsonPrimitive?.contentOrNull)
            ?: return null
        val title = this["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isBlank()) return null
        val plays = this["playCnt"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val cnt = this["programCnt"]?.jsonPrimitive?.longOrNull ?: 0L
        return AlbumHit(
            id = ch,
            name = title,
            coverUrl = this["imgUrl"]?.jsonPrimitive?.contentOrNull,
            artist = listOf(plays, if (cnt > 0) "$cnt 集" else "").filter { it.isNotBlank() }.joinToString(" · "),
            size = cnt,
            sourceId = id,
            kind = "audiobook",
            // 实测 categories/new 的项里带 "free"：false 就是会员/付费专辑
            paid = this["free"]?.jsonPrimitive?.booleanOrNull == false,
        )
    }

    /**
     * 电台列表：`GET https://webapi.qingting.fm/api/mobile/radio`
     * → {title:"热门电台", attrs:[本地台3/省市台-1/网络台407], channels:[{id,cover,name,desc}]}，10 个热门台。
     * 项里没有节目数，desc 是频率介绍，直接当副标题。
     */
    suspend fun hotRadio(): List<AlbumHit> = io {
        val body = runCatching { get("https://webapi.qingting.fm/api/mobile/radio") }.getOrElse {
            YLog.w(id, "热门电台拉取失败: ${it.message}")
            return@io emptyList()
        }
        val arr = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["channels"] as? JsonArray
        }.getOrNull() ?: return@io emptyList()
        arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val rid = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            AlbumHit(
                id = rid,
                name = name,
                coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull,
                artist = o["desc"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                sourceId = id,
                kind = "radio",
            )
        }
    }

    /** 电台地区/网络台：`GET .../api/mobile/radio/filter` → {regionsRes:[{id:407,title:"网络台"},{id:3,title:"北京"}…]} */
    suspend fun radioRegions(): List<Pair<String, String>> = io {
        val body = runCatching { get("https://webapi.qingting.fm/api/mobile/radio/filter") }.getOrElse {
            return@io emptyList()
        }
        val arr = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["regionsRes"] as? JsonArray
        }.getOrNull() ?: return@io emptyList()
        arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val rid = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = o["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            title to rid
        }
    }

    /**
     * 某个地区/网络台的电台列表：`GET .../api/mobile/radiopage/list/<regionId>`
     * → {radioList:[{content_id:339, content_type:"channel", cover, title, description}]}，一次 10 个（实测无分页参数）。
     */
    suspend fun radioByRegion(regionId: String): List<AlbumHit> = io {
        val body = runCatching {
            get("https://webapi.qingting.fm/api/mobile/radiopage/list/$regionId")
        }.getOrElse {
            YLog.w(id, "电台列表拉取失败 $regionId: ${it.message}")
            return@io emptyList()
        }
        val arr = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["radioList"] as? JsonArray
        }.getOrNull() ?: return@io emptyList()
        arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val rid = o["content_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            AlbumHit(
                id = rid,
                name = title,
                coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull,
                artist = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                sourceId = id,
                kind = "radio",
            )
        }
    }

    /**
     * 发现页「听书」分类：蜻蜓的热销榜。
     *
     * 实测 2026-12-10：`GET https://webapi.qingting.fm/api/mobile/rank/hotSaleWeekly`
     * → {"rankinglist":[{title,imgUrl,desc,programCount,playCount,clout,type:"channel",urlScheme:"/vchannels/440290"}]}
     * 一次 30 条，`?page=2` 返回同一份（没有分页参数），所以这一栏是「一次拉完」的热榜。
     */
    suspend fun hotBooks(limit: Int = 30): List<AlbumHit> = io {
        val body = runCatching { get("https://webapi.qingting.fm/api/mobile/rank/hotSaleWeekly") }.getOrElse {
            YLog.w(id, "热销榜拉取失败: ${it.message}")
            return@io emptyList()
        }
        val arr = runCatching {
            AppJson.parseToJsonElement(body).jsonObject["rankinglist"] as? JsonArray
        }.getOrNull() ?: return@io emptyList()
        arr.mapNotNull { it as? JsonObject }.mapNotNull { o -> o.toAlbumHit() }.take(limit)
    }

    /**
     * 发现页「听书」的续接内容：首页推荐按分类切开。
     *
     * `GET https://webapi.qingting.fm/api/mobile/homepage/new`
     * → {rankinglist:[6 条频道], sections:[{name:"小说", urlScheme:"/categories/521/", data:[{title,imgUrl,desc,programCount,playCount,type:"channel",urlScheme:"/vchannels/278..."}]}]}
     * 8 个分类各 5 条，没有分页，正好当热榜后面的「分类推荐」块。
     */
    suspend fun homeSections(): List<Pair<String, List<AlbumHit>>> = io {
        val body = runCatching { get("https://webapi.qingting.fm/api/mobile/homepage/new") }.getOrElse {
            YLog.w(id, "首页推荐拉取失败: ${it.message}")
            return@io emptyList()
        }
        val root = runCatching { AppJson.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return@io emptyList()
        val sections = root["sections"] as? JsonArray ?: return@io emptyList()
        sections.mapNotNull { it as? JsonObject }.mapNotNull { sec ->
            val name = sec["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val list = (sec["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                ?.mapNotNull { it.toAlbumHit() }.orEmpty()
            if (list.isEmpty()) null else name to list
        }
    }

    private fun JsonObject.toAlbumHit(): AlbumHit? {
        val scheme = this["urlScheme"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val chId = scheme.substringAfter("/vchannels/", "").substringBefore('/').ifBlank {
            scheme.substringAfter("/channels/", "").substringBefore('/')
        }
        if (chId.isBlank()) return null
        val title = this["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isBlank()) return null
        val plays = this["playCount"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val count = this["programCount"]?.jsonPrimitive?.longOrNull ?: 0L
        return AlbumHit(
            id = chId,
            name = title,
            coverUrl = this["imgUrl"]?.jsonPrimitive?.contentOrNull,
            artist = listOf(plays, if (count > 0) "$count 集" else "").filter { it.isNotBlank() }.joinToString(" · "),
            size = count,
            sourceId = id,
            kind = "audiobook",
            paid = this["free"]?.jsonPrimitive?.booleanOrNull == false,
        )
    }

    suspend fun searchChannels(keyword: String, size: Int = 6): List<AlbumHit> =
        io {
            val url = "https://webapi.qingting.fm/api/mobile/search/keyword/"
                .toHttpUrl().newBuilder()
                .addPathSegment(keyword)
                .build().toString()
            val body = Fails.guard { get(url) }
            val arr = runCatching {
                AppJson.parseToJsonElement(body).jsonObject["channels"]?.jsonObject?.get("data")?.jsonArray
            }.getOrNull() ?: return@io emptyList()
            arr.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                .mapNotNull { o ->
                    val cid = o["id_str"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (title.isBlank()) return@mapNotNull null
                    AlbumHit(
                        id = cid,
                        name = title,
                        coverUrl = o["cover"]?.jsonPrimitive?.contentOrNull
                            ?.substringBefore("!")?.replace("http://", "https://"),
                        artist = o["podcaster"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        // 频道项给的是一级类目，不是集数，集数要进详情页才知道
                        size = 0L,
                        sourceId = id,
                        kind = "audiobook",
                    )
                }
                .distinctBy { it.id }
                .take(size)
        }

    /**
     * 频道详情页：频道信息 + 节目列表。
     *
     * 实测两条接口：
     *  频道信息  GET /api/mobile/channels/<ch>                     → channel{title,cover,desc,program_count}
     *  节目列表  GET /api/mobile/player/channels/<ch>/pages/<n>    → {pageIndex,pageSize:30,total,programs:[{programId,title,duration,canPlay}]}
     *  （`.../programs/<pid>` 是「以某集为锚点的那一页」，锚点给 0 就是第一页；正经翻页是 `/pages/<n>`）
     *
     * 一次拉 3 页（90 集），再多就慢；note 里如实写总数。
     */
    override suspend fun albumDetail(id: String): AlbumDetail? = io {
        // 参数统一成 id：以前每个源一个名字（albumId/userId/channelId/bookId），UI 只能按 id 硬分派
        val channelId = id
        val info = runCatching {
            AppJson.parseToJsonElement(get("https://webapi.qingting.fm/api/mobile/channels/$channelId"))
                .jsonObject["channel"]?.jsonObject
        }.getOrNull() ?: run {
            YLog.w(id, "频道 $channelId 没取到详情")
            return@io null
        }
        val title = info["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "蜻蜓FM 频道" }
        val total = info["program_count"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: info["program_count"]?.jsonPrimitive?.longOrNull ?: 0L

        val songs = mutableListOf<Song>()
        for (page in 1..3) {
            val body = runCatching {
                get("https://webapi.qingting.fm/api/mobile/player/channels/$channelId/pages/$page")
            }.getOrElse { break }
            val arr = runCatching {
                AppJson.parseToJsonElement(body).jsonObject["programs"]?.jsonArray
            }.getOrNull() ?: break
            if (arr.isEmpty()) break
            arr.mapNotNull { it as? kotlinx.serialization.json.JsonObject }.forEach { p ->
                val pid = p["programId"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                songs += Song(
                    id = pid,
                    sourceId = id,
                    title = p["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    artist = title,
                    album = title,
                    coverUrl = info["cover"]?.jsonPrimitive?.contentOrNull
                        ?.replace("http://", "https://"),
                    durationMs = (p["duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
                    extra = "$channelId|$pid",
                )
            }
        }

        val paid = info["purchase"]?.toString()?.contains("true") == true
        AlbumDetail(
            id = channelId,
            name = title,
            coverUrl = info["cover"]?.jsonPrimitive?.contentOrNull?.replace("http://", "https://"),
            artist = info["podcasters"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "蜻蜓FM" },
            sourceId = id,
            kind = "audiobook",
            description = info["desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
                .ifBlank { info["description"]?.jsonPrimitive?.contentOrNull.orEmpty() },
            totalCount = total,
            songs = songs,
            note = buildString {
                append("共 ${if (total > 0) total else songs.size} 集")
                if (songs.isNotEmpty() && songs.size < total) append("，这里先放前 ${songs.size} 集")
                if (paid) append("；含付费集，非免费的点开会告诉你原因")
            },
        )
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? =
        io {
            // 电台（直播频率）不是节目，没有 programId 可查：extra 里带 live:<radioId> 就直接给直播流。
            // 实测 2026-12-12：lhttp.qtfm.cn/live/<id>/24k.mp3 回 200 audio/mpeg；64k 那条 404。
            if (song.extra.startsWith("live:")) {
                val rid = song.extra.removePrefix("live:")
                val url = "https://lhttp.qtfm.cn/live/$rid/24k.mp3"
                YLog.i(id, "直播流 radio=$rid -> $url")
                return@io StreamInfo(
                    url = url,
                    quality = Quality.STANDARD,
                    sizeBytes = 0L,
                    format = "mp3",
                    headers = mapOf("User-Agent" to Http.UA, "Referer" to "https://www.qingting.fm/"),
                )
            }
            val info = fetchProgram(song) ?: return@io null
            val sale = info["saleStatus"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val audio = info["audioUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (audio.isBlank()) {
                YLog.w(id, "没给播放地址（saleStatus=$sale）: ${song.title}")
                return@io null
            }
            if (sale != "free") YLog.i(id, "非免费内容 saleStatus=$sale，先试播: ${song.title}")
            YLog.i(id, "直链 ${song.title} -> ${audio.take(70)}…")
            StreamInfo(
                url = audio.replace("http://", "https://"),
                quality = Quality.HIGH,
                sizeBytes = 0L,
                format = "m4a",
            )
        }

    override suspend fun lyric(song: Song): String? = null
}
