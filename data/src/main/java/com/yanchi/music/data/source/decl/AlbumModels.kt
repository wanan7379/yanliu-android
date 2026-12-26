package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.SourceSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
/**
 * 多类型内容与歌词的配置模型：专辑卡片、发现页换一批、展开详情、歌词两步走、档位分级。
 *
 * 从 `SourceConfig.kt` 拆出来的第三份。歌词放这里是因为它也走「列表 → 详情」两步，
 * 和多类型的取法同构，理由写在一处比分散写两遍清楚。
 */
/**
 * 一类「容器内容」（专辑 / 主播 / 频道 / 听书专辑）怎么取卡、怎么展开。
 *
 * 放在 `albums` 底下按 [MediaKind] 名索引：`{"albums": {"RADIO": {...}, "AUDIOBOOK": {...}}}`。
 * 卡片用一套和 `search` 同构的字段规则（`id`/`title`(当名字)/`cover`/`artist`/`size`），
 * 所以不用再造一套 DSL。
 */

data class AlbumSpec(
    /** `AlbumHit.kind`：album / host / channel / book，界面按它区分 */
    val kind: String,
    val card: SearchConfig,
    val detail: AlbumDetailSpec? = null,
)

/** 发现页「换一批」：没有榜单接口的站靠一组真实热词轮流搜 */
data class FeedSpec(
    val words: List<String>,
    /** 每页用几个词（荔枝是两个一批，往下滑换下一对） */
    val perPage: Int = 2,
)

data class AlbumDetailSpec(
    /** 曲目列表：`listPath` + `fields` 就是歌曲那套（id/title/artist/cover/duration） */
    val songs: SearchConfig,
    /** 同一个响应里带回的容器信息：名字/封面/总数/备注，值是 JSON 路径 */
    val meta: Map<String, String> = emptyMap(),
    /**
     * 容器信息来自另一个接口时写这里（蜻蜓：频道信息在 `channels/{id}`，
     * 节目在 `player/channels/{id}/pages/{n}`，两个 URL）。
     * 给了它，`meta` 就从这份响应里查；`songs` 那一路只管曲目。
     */
    val info: SearchConfig? = null,
    /**
     * 曲目列表要拉几页再拼起来（`${page1}` 从 1 递增）。
     * 蜻蜓的频道页一页 30 集，首屏要前 3 页；默认 1 就是原来的单请求行为。
     */
    val pages: Int = 1,
)

/**
 * 一条「按响应决定音质」的规则：`path` 取值，`min` 比大小或 `equals` 比相等，命中就报 [quality]。
 */
data class QualityRule(
    val path: String,
    val min: Long? = null,
    val equals: String? = null,
    /** 取值**包含**这段子串就命中（布谷：直链带 `.flac` 就是无损，不用比数字） */
    val contains: String? = null,
    val quality: Quality,
)

/**
 * 歌词：找候选 → 拿 id/accesskey → 下 LRC。
 *
 * 只用两步，不做「歌词候选列表/翻译/逐字」——那三种各家结构差太远，
 * 塞进配置层会长成一个脚本语言，这和当初不做 QuickJS 的理由一样。
 */
data class LyricConfig(
    /** 第一步可省：5sing 那种一个请求就带回 `dynamicWords` 的源，只写 `download` 就够 */
    val searchUrl: String?,
    val searchParams: Map<String, String>,
    val searchHeaders: Map<String, String>,
    /** 候选在响应里的位置，如 `candidates[0]`；不给就用整个响应 */
    val listPath: String?,
    /** 取 id 的路径（默认 `id`） */
    val idPath: String,
    /** 取 accesskey 的路径（默认 `accesskey`），没有就留空串 */
    val keyPath: String,
    val downloadUrl: String,
    val downloadParams: Map<String, String>,
    val downloadHeaders: Map<String, String>,
    /** 内容在下载响应里的路径（默认 `content`） */
    val contentPath: String,
    /** 内容是 base64（酷狗是） */
    val base64: Boolean,
    /** 只接受包含这个标记的结果，默认 `[0`——防止把一段 HTML 当歌词 */
    val mustContain: String,
    /** 下载步的 POST body，语义同 `search.body`（音乐库的歌词就是 POST 表单问出来的） */
    val downloadBody: Map<String, String> = emptyMap(),
    /** 下载 body 的 Content-Type；null = 表单 */
    val downloadContentType: String? = null,
    /** 从下载到的 HTML 里按选择器取（`a|b` 依次试）；元素里的 `<br>` 换成换行 */
    val downloadSelector: String? = null,
)

data class Tier(
    val params: Map<String, String>,
    val quality: Quality,
    val format: String,
    /** 这一档自己的取值路径；不给就用 `stream.urlPath` */
    val urlPath: String? = null,
    /** 这一档自己的体积路径；不给就用 `stream.sizeFrom` */
    val sizeFrom: String? = null,
    /** 这一档自己的格式路径；不给就用 `stream.formatFrom` */
    val formatFrom: String? = null,
)
