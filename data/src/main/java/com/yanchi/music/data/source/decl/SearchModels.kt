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
 * 搜索那一段的配置模型：`search` 段本身，加上行过滤、详情补字段、补搜一轮。
 *
 * 从 `SourceConfig.kt` 拆出来的第二份。四块按执行顺序排：切行 → `filters` → `enrich` → 补搜。
 */
data class SearchConfig(
    val url: String,
    val method: String,
    val params: Map<String, String>,
    val headers: Map<String, String>,
    val raw: Boolean,
    /**
     * 这条搜索请求要不要挂登录态 Cookie。默认要。
     *
     * 关掉的理由只有一个：**带了反而更糟**。QQ 音乐老搜索接口
     * `client_search_cp` 实测——带 `c.y.qq.com` 的登录 Cookie 回 500 空 body，
     * 同一个 URL 不带 Cookie 回 200 和 19KB JSON。它的 cookie 得配 `g_tk`/`skey`
     * 那套签名参数才认，只挂一枚裸 Cookie 是被拒的。
     *
     * 所以「登录了反而搜不到」不是登录没生效，是登录态挂错了请求：
     * 取流要登录（要高品质），搜索不能带。开关按段开，不按源开。
     */
    val cookie: Boolean = true,
    /** 结果条数上限，模板，通常写 `"${size}"` */
    val limit: String?,
    val fields: Map<String, FieldRule>,
    val coverBase: String?,

    // ---- json 模式 ----
    val listPath: String?,

    /**
     * 一次响应里有好几组同类条目时，把它们的路径都写进来，按顺序合并成一张列表。
     *
     * 典型形态：搜索响应里并排放着几组同类条目（书 / 专辑 / 朗读，或歌曲 / MV），
     * 结构完全一样、只是分类不同。只写 `listPath` 就只能拿到其中一类，
     * 用户搜一样东西却只出现别的类型——这不是「站点只有这些」，是我们自己丢了几份。
     *
     * 与 [listPath] 二选一，写了这个就优先用它。
     */
    val listPaths: List<String> = emptyList(),

    // ---- regex 模式 ----
    val regexItems: String?,
    val regexDotall: Boolean,
    val regexMultiLine: Boolean,

    // ---- dom 模式 ----
    val domItems: String?,

    /**
     * POST body 的键值对，模板写法与 [params] 一致。
     *
     * 空 = 不带 body（GET，或 body 在 URL 里的站）。非空就按 [contentType] 编码：
     * 默认 `application/x-www-form-urlencoded`（表单，会自动 URL 编码）；
     * 写成含 `json` 的类型就按 JSON 对象发。
     */
    val body: Map<String, String> = emptyMap(),
    /** body 的 Content-Type；null = 表单 */
    val contentType: String? = null,

    /** 搜索请求的签名（千千：排序拼接 + secret + md5） */
    val sign: SignSpec? = null,

    /**
     * 这次请求**不走 OkHttp，改由一个专门开的 WebView 代发**。
     *
     * 给的是「页面自己发出来的那条请求」——它天然带着这套浏览器身份（`_uuid` / `b_lsid` /
     * `buvid_fp` / `xm-sign` 之类由页面 JS 现算、绑 navigator 与 canvas 的东西）。
     * 复刻这些等于自研浏览器指纹，没有维护底；借页面上下文是唯一稳的解法
     * （抖音从 0.18.15 起就是这么跑的）。详见 [ViaSpec]。
     */
    val via: ViaSpec? = null,

    /**
     * 带空格的词搜出 0 条时，用第一个词再搜一次（乐多多）。
     *
     * 这类站点的搜索是整串匹配，「周杰伦 晴天」等于要求标题里同时有两个词，命中率极低；
     * 退化成「周杰伦」反而有结果。默认关，别让所有源都偷偷多打一次请求。
     */
    val retryFirstWord: Boolean = false,

    /**
     * `extra` 结构化：一个 key 一个 JSON 路径，拼成 JSON 字符串塞进 `Song.extra`。
     *
     * 酷狗三档哈希（`FileHash` / `HQFileHash` / `SQFileHash`）必须同时带上，
     * 取流时按档挑一个——这就是 `extra` 不能只存字符串的原因。
     * 也可以写成完整规则（`{"path":"href","pattern":"/s/(\\w+)"}`）：夸克分享链接的 pwd_id
     * 就藏在 `href` 里，得靠正则抠出来才进得了 `extra`。规则对 json/dom/regex 三种行都生效。
     */
    val extraFields: Map<String, FieldRule> = emptyMap(),

    /**
     * 把这几个状态码当成「没有结果」而不是故障。
     *
     * 歌曲宝、放屁网这种老站，「搜不到」不给你空列表，直接 404——
     * 当成接口坏了会报错给用户看，当成空列表才是它真正的意思（`/s/青花瓷` 是 200，冷门词是 404）。
     */
    val emptyOn: List<Int> = emptyList(),

    /**
     * 这些状态码要退避重试而不是立刻报错。
     *
     * QQ 音乐搜索连打几次就回 500（风控，命中就整段时间 500），等一秒再来往往就好；
     * 立刻抛错等于把可恢复的抖动变成一轮搜索失败。
     */
    val retryOn: List<Int> = emptyList(),
    val retryTimes: Int = 3,
    val retryDelayMs: Long = 1500,

    /**
     * 一轮搜不全就再问一轮：每项给一组 `params`/`body` 覆盖，结果按 id 合并去重。
     * `min` 是「首轮少于几条才补」，不写就总是补。
     */
    val fallbacks: List<FallbackSpec> = emptyList(),

    /**
     * 列表行的过滤条件：一个响应里混了多种东西时，只留想要的那类。
     *
     * 蜻蜓的搜索 `all.data` 是节目和频道混排的（`type` 有 `program_ondemand` 和
     * `channel_ondemand`），不过滤就会把频道 id 当节目 id 拿去取流。
     * 只对 json 行生效（正则/dom 行没有路径可查，原样放行）。
     */
    val filter: FilterSpec? = null,
)

/**
 * 一行要不要留：取 [path] 的值，任一条给了的规则都没被违反才算过。
 * 例：`{"path":"type","startsWith":"program"}`。
 */
data class FilterSpec(
    val path: String,
    val startsWith: String? = null,
    val contains: String? = null,
    val notContains: String? = null,
    val equals: String? = null,
) {
    fun accept(v: String?): Boolean {
        val s = v.orEmpty()
        if (startsWith != null && !s.startsWith(startsWith)) return false
        if (contains != null && !s.contains(contains)) return false
        if (notContains != null && s.contains(notContains)) return false
        if (equals != null && s != equals) return false
        return true
    }
}

/**
 * 补一次时长（见 [SourceConfig.enrich]）。只有「搜索列表不带时长」的站需要。
 */
data class EnrichSpec(
    /** 要打的那个接口，模板里可以用 `${extra.*}` / `${songIdBare}` */
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val params: Map<String, String> = emptyMap(),
    /** 时长在响应里的路径（`programInfo.duration`） */
    val durationPath: String,
    /** 该值的单位：`s`（默认，乘 1000）或 `ms` */
    val unit: String = "s",
)

/** 补搜一轮：覆盖 `params` / `body` 里的几项，再发一次同样的请求，结果合并去重 */
data class FallbackSpec(
    val params: Map<String, String> = emptyMap(),
    val body: Map<String, String> = emptyMap(),
    /** 首轮少于这么多条才补；不写就总是补 */
    val min: Int? = null,
)
