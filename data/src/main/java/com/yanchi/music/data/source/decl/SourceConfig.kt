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
 * 一个源的**声明式**描述：只写「URL 怎么拼、header 长什么样、字段藏在哪」。
 *
 * 支持三种取数方式，按源的实际形态挑，不要硬套：
 * - **json**：结果在某个数组里（酷我、Audius、咪咕这类）
 * - **regex**：整页一个正则 findAll，每个 match 用分组取字段（xmfwav、htqyy 这类老站点）
 * - **dom**：jsoup 选择器（yinyuedao 这类规整的 HTML）
 *
 * 硬边界：需要签名/加密的（抖音 a_bogus、B 站 WBI、网易云 eapi、各家 md5 sign）、
 * 要先换 token 再请求的、`extra` 里塞结构化载荷的（酷狗），一律继续写 Kotlin。
 */
data class SourceConfig(
    val schema: Int,
    val id: String,
    val displayName: String,
    val group: String,
    val note: String,
    val probeUrl: String?,
    val musicdlClient: String?,
    val login: Boolean,
    /**
     * 这个源要**借哪个源的登录态**：夸克分享站（黑山/开开/5song/歌曲客/歌曲海/下个吧/音乐岛）
     * 自己站内没有账号，取流全靠用户的夸克网盘登录。写 `"quark"` 就够了。
     *
     * 以前 `login=false` 一写，界面就只能说「免登录 · 站内无账号」——用户照着这句话去点，
     * 搜到歌、点了播，然后卡在 401，还以为是 App 坏了。登录态不诚实，等于没有。
     */
    val requiresLogin: String? = null,
    val kinds: Set<MediaKind>,
    val qualities: List<Quality>,
    val vars: Map<String, String>,
    val search: SearchConfig,
    val stream: StreamConfig?,
    /** 歌词：两步（找候选 → 下 LRC）。不写就是没有歌词，和以前 `lyric()` 恒 null 一样 */
    val lyric: LyricConfig? = null,
    /** 源级引导：第一次联网前跑一次，取到的值进全局变量；`cookie` 指定的那条拼进所有请求的 Cookie */
    val boot: BootSpec? = null,
    /** 按内容类别（`AUDIO`/`RADIO`/`AUDIOBOOK`/`VIDEO`）声明「卡 + 详情」怎么取 */
    val albums: Map<String, AlbumSpec> = emptyMap(),
    /** 按内容类别声明「换一批」用的热词表 */
    val feeds: Map<String, FeedSpec> = emptyMap(),
    /**
     * 响应体解密。白名单，只认框架里已有的算法——配置不能自己指定密钥或算法。
     *
     * - `null` / `"none"`：不处理
     * - `"migu"`：咪咕的滚动异或（`AB CD 01` 开头或 `signature: 1` 头），算法见 `MiguCrypto`
     *
     * 明文响应会自动原样放行（算法自带自检），所以写一次就够，不用按接口分。
     */
    val decode: String? = null,
    /**
     * 从**本地登录态**里取变量：源需要「用户在 App 里登录过才有」的值时用这个。
     *
     * ```json
     * "cookieVars": {
     *   "uin": { "domain": "y.qq.com", "pattern": "(?:^|;\\s*)(?:uin|wxuin)=([^;]+)", "trimStart": "o0", "default": "0" }
     * }
     * ```
     *
     * 和 `boot` 的区别：`boot` 是**发一次请求**从服务端换值（煎饼搜的 `mk_visit`），
     * 这里是**读本地**（`CookieStore`，App 内 WebView 登录后落地的 Cookie）。所以它每次取值都现读，
     * 登录/登出立刻生效，不用重启也不用清缓存。
     *
     * 取不到不抛错，落 [CookieVar.default]——搜索这类免登录接口不该被登录态拖死，
     * 「必须登录才有」的那一步（取流）自己会因为空值/默认值失败，日志里有接口回的原话。
     */
    val cookieVars: Map<String, CookieVar> = emptyMap(),
    /**
     * 搜索结果缺时长时怎么补：拿一行 Song 的变量（含 `${extra.*}`）再打一次接口取秒数。
     *
     * 蜻蜓的搜索项里没有时长，咪咕的列表也没有——界面那一列就一直显示 `--:--`，
     * 只能靠每首单独问一次详情。默认不写 = 这个源不补。
     */
    val enrich: EnrichSpec? = null,
) {

    fun spec(): SourceSpec = SourceSpec(
        id = id,
        displayName = displayName,
        kinds = kinds,
        group = group,
        note = note,
        musicdlClient = musicdlClient,
        probeUrl = probeUrl,
        login = login,
    )
}

/**
 * 一个字段怎么取、怎么洗。写法有两种：
 *
 * ```json
 * "title": "name|songName"                                  // 简写：只给路径
 * "title": { "path": "name", "stripTags": true, "before": "&" }
 * ```
 *
 * 取值顺序：先取原始串（JSON 路径 / 正则分组 / DOM 选择器），再按
 * `pattern` → `stripTags` → `before` → `replace` → `trim` → `prefix` 依次加工。
 */
data class FieldRule(
    /** JSON 路径，多个候选用 | 分隔 */
    val path: String? = null,
    /** regex 模式下取第几个分组（1 起） */
    val group: Int? = null,
    /** dom 模式：在 item 元素内再选一层 */
    val selector: String? = null,
    /** dom 模式：取属性名；不给就取 text() */
    val attr: String? = null,
    /** 对取到的原始串再跑一次正则（regex 模式可不给 group，直接用 pattern 的分组） */
    val pattern: String? = null,
    /**
     * 数组整列聚合：路径写 `artist[*].name`，取到的每个元素用 [join] 连起来（千千的 `、`）。
     * 不给 join 时按原行为只取第一个。
     */
    val join: String = "",
    val prefix: String = "",
    /** 拼在尾部（QQ 音乐封面是「前缀 + albummid + `.jpg`」，只有前缀拼不出来） */
    val suffix: String = "",
    val trim: Boolean = true,
    val stripTags: Boolean = false,
    /** 截断到某个分隔符之前，如 `&`（下歌吧把「歌名&歌手」塞在一个字段里） */
    val before: String? = null,
    val replace: List<Pair<String, String>> = emptyList(),
    /** 这个字段为空就丢掉整条；id / title 恒为 true */
    val required: Boolean = false,
    /** duration 单位：`sec`（默认）/`ms`/`mmss` */
    val unit: String? = null,
    /** 不取值，直接写死。iTunes 只给 30 秒试听，时长就照实写 30000，不拿整曲时长骗进度条 */
    val fixed: String? = null,

    /** 先按 path/regex/selector 取到一段 JSON 文本，再按这个路径进去取一个标量（`window.appData` 那种埋串） */
    val thenPath: String? = null,
    /** 取不到时用的兜底值 */
    val default: String? = null,
    /**
     * 字段级解码，目前只认 `base64`。
     *
     * 别和源级 [SourceConfig.decode] 混：那个解的是**整个响应体**（咪咕的滚动异或），
     * 这个解的是**一个字段**（歌曲客 / 歌曲海的 `window.mp3_extra_url` 是换过字再 base64 的串）。
     * 换字用 `replace` 表达（`#`→`H`、`%`→`S`），这里只管解码，两件事不糅在一起。
     */
    val decode: String? = null,
    /**
     * `decode` 之后再跑一次正则取第 1 个分组。
     *
     * 歌曲客的字段是「换字 + base64」的整条 URL，解出来是 `https://pan.quark.cn/s/fff11e…`，
     * 而夸克 token 接口只要裸 pwd_id。一个 FieldRule 只有一个 `pattern`（在解码之前跑），
     * 所以需要第二刀——和 [thenPath]（JSON 里再进一层）是一对。
     */
    val thenPattern: String? = null,
)

/**
 * `via`：借一个专门开的 WebView 的**页面身份**发这次请求。
 *
 * 为什么需要它：有些站点要的不是一个能算出来的参数，而是「这台浏览器」——`_uuid`、`b_lsid`、
 * `buvid_fp`、xm-sign 这些由页面 JS 现算、还绑 navigator/canvas 的东西。Kotlin 里复刻等于
 * 自研浏览器指纹，规则一变就全废。做法改成：打开站点自己的页面 → 截住它**自己发出**的那条请求 →
 * 在同一页面里 `fetch` 复放一次 → 把 body 交给原来的解析管道（`listPath` / `fields` 全都不变）。
 *
 * 配置长相：
 * ```json
 * "search": {
 *   "via": { "web": "https://www.ximalaya.com/search/${keyword:path}",
 *            "match": "revision/search", "cookieHost": "www.ximalaya.com" },
 *   "listPath": "data.track.docs",
 *   "fields": { "id": "id", "title": "title" }
 * }
 * ```
 *
 * 代价要清楚：一次搜索开一个 WebView（实测页面就绪到拿到 body 一到数秒），比纯 HTTP 贵得多，
 * 所以框架对「同一页面 + 同一 match」做了 3 分钟缓存；**别拿它当常规通路**，
 * 只在纯 HTTP 确实过不去时才用。
 */
data class ViaSpec(
    /** 先打开哪个页面。模板写法同 `url`，可写 `${keyword:path}`（路径段已编码） */
    val page: String,
    /** 页面自己发出的请求里，URL 含这段子串就是目标（如 `revision/search`、`/aweme/post/`） */
    val match: String,
    /** 等页面发出这条请求的上限，默认 20 秒；拿到后还要再等 fetch 回来（额外 25 秒兜底） */
    val waitMs: Long = 20_000,
    /** 灌哪个域的登录态（`CookieStore` 里那份）。null = 不灌，用 WebView 自己的 */
    val cookieHost: String? = null,
    /** 手机 UA 还是桌面 UA。页面给不同 UA 发不同接口，选错就截不到 */
    val mobileUa: Boolean = true,
    /** 页面完成后再补一次点击的 JS（有些接口点了才发） */
    val click: String? = null,
    /**
     * 先试原生直连，不行才开页面。默认 true。
     *
     * 理由（2026-12-26 实测）：开一次页面是 1.2~6 秒起步，而多数风控认的是「这台浏览器是谁」，
     * 拿登录态 Cookie 走 OkHttp 就能过。带 App 登录态实测：抖音 feed 裸 POST 200/2.85MB、
     * B 站 wbi/view 与 search 裸打 code=0。所以开页应当退成**兜底**，不是首选。
     * 只有确实需要页面现算签名的站（抓不到可复用签名）才写 `"native": false`。
     */
    val native: Boolean = true,
)

data class SearchConfig(
    val url: String,
    val method: String,
    val params: Map<String, String>,
    val headers: Map<String, String>,
    val raw: Boolean,
    /** 结果条数上限，模板，通常写 `"${size}"` */
    val limit: String?,
    val fields: Map<String, FieldRule>,
    val coverBase: String?,

    // ---- json 模式 ----
    val listPath: String?,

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

/**
 * 取可播放直链。三选一：
 * - **direct**：不发请求，直接按模板拼（Audius 的 `/tracks/{id}/stream`）
 * - **match**：请求后从响应体里正则抓 URL（xmfwav 的详情页 `url: '...'`）
 * - **urlPath**：请求后从 JSON 里取路径（酷我、咪咕）
 *
 * `tiers` 非空时走多档降级，每档可以自带参数（咪咕的 `level=`、酷我的 `br=`）。
 */
data class StreamConfig(
    val url: String?,
    val method: String,
    val params: Map<String, String>,
    val headers: Map<String, String>,
    val raw: Boolean,
    val urlPath: String?,
    /**
     * 从响应体里抓直链，写一个就是单段；写数组就是多段按顺序拼。
     *
     * htqyy 必须多段：播放页把地址拆成 `fileHost` 和 `mp3` 两半
     * （`http://s1.htqyy.com/play9/` + `267/mp3/1`），少一段就是个 404。
     */
    val match: List<String>,
    /** 多段 match 的拼接符，默认空串 */
    val join: String,
    val direct: String?,
    val tiers: List<Tier>,
    /** 非 tiers 模式下给的固定音质/格式 */
    val quality: Quality,
    val format: String,
    /** format 跟着直链后缀走（.ogg/.flac/.mp3） */
    val formatFromUrl: Boolean,
    /**
     * 音质也跟着直链后缀走：`.flac/.wav/.ape` 报无损，`.mp3` 报高品。
     *
     * 夸克系（kkws / 黑山）同一条下载链接背后可能是 FLAC 也可能是 MP3——详情页里写着格式，
     * 但 flow 分支拿到直链时那个字段已经过去了。按后缀判是唯一还能拿到的事实；
     * 判不出来就退回 quality，不硬编一个好听的说法。
     */
    val qualityFromUrl: Boolean,
    /** 先请求一次，非 2xx 就当不可用，避免把 404 交给播放器 */
    val probe: Boolean,
    /** 抓到的直链再做一次字符串替换（xmfwav 的 http→https 混用） */
    val replace: List<Pair<String, String>>,
    /**
     * 播放直链时要带的头，不写就用 [headers]。
     * htqyy 的 CDN 不带 Referer 直接 403，带上就 206 audio/mpeg——实测过。
     */
    val playHeaders: Map<String, String>,
    /**
     * 按直链域名把这几个头摘掉。
     *
     * 聚合站（mitu / buguyy）转出来的是酷我 CDN，酷我只认 UA，
     * 多带一个 `Referer: 聚合站` 反而被 CDN 当盗链挡掉；同一份配置里另外几家又必须要 Referer，
     * 所以这件事只能按「最终直链」的域名判，不能按源判。
     */
    val playHeadersOff: Map<String, List<String>> = emptyMap(),
    /**
     * 降级链超出偏好时仍然往上试。
     *
     * 千千就是这样：选「标准」时它先试 1，拿不到还会试 2、试 3。默认（false）只试不高于偏好的档，
     * 没拿到就认失败——那会让「选标准也能听」变成「选标准就废」，所以老源迁过来要显式打开。
     */
    val tryAllTiers: Boolean = false,
    /** 取流请求的签名，规则同 [SearchConfig.sign] */
    val sign: SignSpec? = null,

    /** 格式从响应里取（酷狗 `extName`），优先于 `format` / `formatFromUrl` */
    val formatFrom: String? = null,

    /** 体积从响应里取（酷狗 `fileSize`），取不到仍是 0 */
    val sizeFrom: String? = null,

    /**
     * 按响应报档：酷狗同一首歌可能回 128k，硬标无损就是骗进度条。
     *
     * 规则按书写顺序匹配，第一个命中生效；都不中就退回档位自己声明的 `quality`。
     */
    val qualityBy: List<QualityRule> = emptyList(),

    /** 取流请求的 POST body，语义同 `search.body` */
    val body: Map<String, String> = emptyMap(),
    /** 取流 body 的 Content-Type；null = 表单 */
    val contentType: String? = null,

    /** 取流前先问一次（歌曲宝的 play_id 藏在详情页里），结果进 `${p.*}` */
    val prepare: StepSpec? = null,
    /** 不读 body，直接要 HTTP 302 之后那个地址（煎饼搜的 api.php） */
    val follow: Boolean = false,
    /** `follow` 时末端地址仍含这个串就算失败——说明根本没跳出去，还停在壳站上 */
    val followNotHost: String? = null,
    /**
     * 多步带状态的取流流程（夸克转存的六步）。非空时 `url`/`tiers`/`direct` 都不参与，
     * 直链取最后一步 `take` 里唯一那个值，或者 `urlPath` 从最后一步响应里取。
     */
    val flow: List<FlowStep> = emptyList(),

    /**
     * 直播流：`Song.extra` 以 [prefix] 开头时，不发请求直接按 [url] 拼。
     *
     * 界面会自己造 `extra = "live:<频率 id>"` 的 Song 交给源（播放器靠这个前缀识别「在放直播、
     * 不能拖进度」），而直播地址是固定模板，没有节目接口可查。蜻蜓：
     * `https://lhttp.qtfm.cn/live/<id>/24k.mp3`（实测 200 audio/mpeg，64k 那条 404）。
     */
    val live: LiveStream? = null,
)

/** 见 [StreamConfig.live] */
data class LiveStream(
    val prefix: String,
    /** 模板，`${songIdBare}` 是 `live:123` 去掉前缀后的 `123` */
    val url: String,
    val quality: Quality = Quality.STANDARD,
    val format: String = "mp3",
    val headers: Map<String, String> = emptyMap(),
)

/**
 * 一次「先问一句」的请求：发出去，再从响应里按 [take] 取几个值。
 *
 * 只用在一处：[StreamConfig.prepare]。取值规则复用 [FieldRule]，所以正则分组、jsoup 选择器、
 * JSON 路径都能用；值本身埋在一段被转义的 JSON 串里，就用 `thenPath` 再进一层。
 */
data class StepSpec(
    val url: String,
    val method: String = "GET",
    val params: Map<String, String> = emptyMap(),
    val headers: Map<String, String> = emptyMap(),
    val body: Map<String, String> = emptyMap(),
    /**
     * 整段 JSON 当 body（模板化后解析）。
     *
     * `body` 只能给「名=值」的表单；夸克要 `"fids":["…"]` 这种嵌套数组，拼不出来。
     * 两者互斥，[bodyJson] 优先。
     */
    val bodyJson: String? = null,
    val contentType: String? = null,
    val raw: Boolean = false,
    val sign: SignSpec? = null,
    val take: Map<String, FieldRule> = emptyMap(),
    /**
     * 备选地址：主 [url] 取不到 [take] 里的值时依次换。
     *
     * 黑山的 FLAC 通道（`?t=0`）对少数歌不给链接，得退到 MP3（`?t=1`）；
     * 五音有多个 `data-t` 通道。以前这些回退只能写死在 Kotlin 里。
     */
    val alt: List<String> = emptyList(),
    /**
     * 备选请求体：地址不变、`bodyJson` 逐个换。
     *
     * 5song 的 `/play/songdown.php` 就是这种：URL 固定，`t` 参数决定「FLAC 通道（0）」还是
     * 「MP3 通道（1）」，详情页只告诉你有哪些通道，拿哪个还得挨个问。
     * [alt] 管地址、这个管 body，两者不混写。
     */
    val altBodies: List<String> = emptyList(),
)

/**
 * 流程里的一步：发请求 → 按 `take` 取值 → 存成 `${name}`（或 `takeAll` 成整列）给后面用。
 *
 * 夸克转存是六步带状态：分享 token → 目录 fid → 我网盘的 fid → 转存拿 task → 轮询 task → 要下载地址。
 * 中间四个值都得留给下一步，`prepare`（单步）和 `follow`（302）都表达不了。
 */
data class FlowStep(
    val name: String,
    val step: StepSpec,
    /** 轮询：`path` 的值等于 `until` 才往下走（夸克 `data.status == 2` 表示转存完成） */
    val poll: PollSpec? = null,
)

data class PollSpec(
    val path: String,
    /** 到这个值就停，如 `"2"` */
    val until: String,
    val times: Int = 5,
    val delayMs: Long = 800,
)

/**
 * 源级引导：只在第一次联网前跑一次，取到的值进全局变量。
 *
 * 煎饼搜的首页是 494 字节壳页，JS 自己往 document.cookie 里写 `mk_visit=…`；
 * 不带这枚 cookie，后面的请求永远只拿壳页。[cookie] 指出 [step] 里哪个值要当 Cookie 带下去，
 * 该值需已含 `名=值`（正则里把 `mk_visit=` 一起抓进来最省事）。
 */
data class BootSpec(
    val step: StepSpec,
    /** 引导取到的哪个值当 Cookie（塞进后续每个请求的 Cookie 头） */
    val cookie: String? = null,
    /**
     * 引导取到的值当**请求头**用：`{ "X-Token": "sess" }` = 把 take 里的 `sess` 放进 `X-Token` 头。
     *
     * 有些站根本不看 Cookie，登录态是某个自定义头（`X-Token` / `Authorization` / `x-qn-token`）。
     * 以前只能塞 Cookie 头，这类站就只能手写源；现在配置里声明一下就行。
     */
    val header: Map<String, String> = emptyMap(),
)

/**
 * 从本地登录 Cookie 里抠一个变量。
 *
 * QQ 音乐要的就是这个：取流请求体里得带 `uin`，它躺在 `CookieStore` 里 y.qq.com 的登录 Cookie 上，
 * 形如 `uin=o0123456`（前面那个 `o` 要去掉）。服务端并不会下发它，所以 `boot` 那套换不来。
 */
data class CookieVar(
    /** 去哪个域取 Cookie；`CookieStore` 自己会按主域/二级域兜底 */
    val domain: String,
    /**
     * 取第几段（从 1 起）；**不写就是整串 Cookie**。
     *
     * 整串的用法：有些站不认 Cookie 头，而是要求把登录态原样放进某个请求头
     * （`X-Cookie`、`Authorization`、`x-qn-token` 这类），那就 `"sess": { "domain": "…" }`
     * 再在 headers 里写 `"X-Cookie": "${sess}"`——headers 会做模板填充，这条链是通的。
     */
    val pattern: String? = null,
    val group: Int = 1,
    /** 去掉开头这些字符（`"o0"` 把 `o0123456` 变成 `123456`） */
    val trimStart: String? = null,
    /** 取不到或抠出来是空串时用这个值 */
    val default: String = "",
)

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

/** 补搜一轮：覆盖 `params` / `body` 里的几项，再发一次同样的请求，结果合并去重 */
data class FallbackSpec(
    val params: Map<String, String> = emptyMap(),
    val body: Map<String, String> = emptyMap(),
    /** 首轮少于这么多条才补；不写就总是补 */
    val min: Int? = null,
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

/** 把 JSON 文本读成 [SourceConfig]。只认 schema=1，其余直接报错，不猜。 */
object SourceConfigParser {

    const val SCHEMA = 1

    /**
     * `sign.kind` 的白名单。
     * - `wbi`：B 站，整条 query（`wts` + `w_rid`）由 `core/crypto/WbiSign` 自产，配置只写一行点名。
     *
     * 加值必须同步补 `DeclarativeSource.callRaw` 的执行分支，否则配置写了名字却不签。
     */
    private val SIG_KINDS = listOf("wbi")

    fun parse(text: String): SourceConfig {
        val o = AppJson.parseToJsonElement(text).jsonObject
        val schema = o.str("schema")?.toIntOrNull() ?: SCHEMA
        require(schema == SCHEMA) { "schema=$schema 不认识，当前只认 $SCHEMA" }

        val id = o.str("id")?.trim().orEmpty()
        require(id.isNotEmpty()) { "缺 id" }
        require(id.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "id 只允许字母数字下划线：$id" }
        val name = o.str("displayName")?.trim().takeUnless { it.isNullOrEmpty() } ?: id

        val search = o.obj("search") ?: error("缺 search 段")
        // 判模式要看对象在不在，不能看 str()——regex / dom 是对象，str() 恒为 null
        val mode = when {
            search.obj("regex") != null -> "regex"
            search.obj("dom") != null -> "dom"
            search.str("listPath") != null -> "json"
            else -> error("search 必须给 listPath / regex / dom 之一")
        }

        val cfg = SourceConfig(
            schema = schema,
            id = id,
            displayName = name,
            group = o.str("group") ?: SourceSpec.GROUP_AGGREGATE,
            note = o.str("note").orEmpty(),
            probeUrl = o.str("probeUrl"),
            musicdlClient = o.str("musicdlClient"),
            login = o.str("login")?.toBooleanStrictOrNull() ?: false,
            requiresLogin = o.str("requiresLogin")?.takeIf { it.isNotBlank() },
            kinds = o.strList("kinds")
                .mapNotNull { runCatching { MediaKind.valueOf(it.uppercase()) }.getOrNull() }
                .toSet()
                .ifEmpty { setOf(MediaKind.AUDIO) },
            qualities = o.strList("qualities")
                .mapNotNull { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                .ifEmpty { Quality.fallbackChain },
            vars = o.map("vars"),
            search = parseSearch(search, mode),
            stream = o.obj("stream")?.let { parseStream(it) },
            lyric = o.obj("lyric")?.let { parseLyric(it) },
            boot = o.obj("boot")?.let { parseBoot(it) },
            albums = o.obj("albums")?.entries?.mapNotNull { (k, v) ->
                val a = v as? JsonObject ?: return@mapNotNull null
                val card = a.obj("card")?.let { parseSearch(it, "json") } ?: return@mapNotNull null
                k.uppercase() to AlbumSpec(
                    kind = a.str("kind") ?: "album",
                    card = card,
                    detail = a.obj("detail")?.let { d ->
                        AlbumDetailSpec(
                            songs = parseSearch(d, "json"),
                            meta = d.map("meta"),
                            info = d.obj("info")?.let { parseSearch(it, "json", needSongFields = false) },
                            pages = d.str("pages")?.toIntOrNull()?.coerceIn(1, 20) ?: 1,
                        )
                    },
                )
            }?.toMap().orEmpty(),
            decode = o.str("decode")?.trim()?.takeIf { it.isNotEmpty() },
            cookieVars = o.obj("cookieVars")?.entries?.mapNotNull { (k, v) ->
                val rule = when (v) {
                    is JsonPrimitive -> CookieVar(domain = v.contentOrNull.orEmpty())
                    is JsonObject -> CookieVar(
                        domain = v.str("domain").orEmpty(),
                        pattern = v.str("pattern")?.takeIf { it.isNotBlank() },
                        group = v.str("group")?.toIntOrNull() ?: 1,
                        trimStart = v.str("trimStart")?.takeIf { it.isNotEmpty() },
                        default = v.str("default").orEmpty(),
                    )
                    else -> null
                } ?: return@mapNotNull null
                if (rule.domain.isBlank()) error("cookieVars.$k 缺 domain") else k to rule
            }?.toMap().orEmpty(),
            enrich = o.obj("enrich")?.let { e ->
                EnrichSpec(
                    url = e.str("url")?.takeIf { it.isNotBlank() } ?: error("enrich 缺 url"),
                    headers = e.map("headers"),
                    params = e.map("params"),
                    durationPath = e.str("durationPath")?.takeIf { it.isNotBlank() }
                        ?: error("enrich 缺 durationPath"),
                    unit = e.str("unit") ?: "s",
                )
            },
            feeds = o.obj("feeds")?.entries?.mapNotNull { (k, v) ->
                val f = v as? JsonObject ?: return@mapNotNull null
                val words = f.strOrList("words")
                if (words.isEmpty()) return@mapNotNull null
                k.uppercase() to FeedSpec(words = words, perPage = f.str("perPage")?.toIntOrNull() ?: 2)
            }?.toMap().orEmpty(),
        )

        // 签名写在配置里，算错不会当场报错——所以装载前先按自检向量验一遍，对不上就不装这条源。
        listOfNotNull(cfg.search.sign, cfg.stream?.sign).forEach { spec ->
            Signs.problem(spec)?.let { error("$id 的 sign $it") }
        }
        return cfg
    }

    private fun parseSearch(o: JsonObject, mode: String, needSongFields: Boolean = true): SearchConfig {
        // `albumDetail.info` 这类只取容器信息的请求没有 fields（它不产 Song），放行
        val fieldsObj = o.obj("fields")
        if (needSongFields) require(fieldsObj != null) { "search.fields 缺失" }
        val fields = fieldsObj?.let { parseFields(it) }.orEmpty()
        if (needSongFields) {
            require(fields.containsKey("id")) { "search.fields 缺 id" }
            require(fields.containsKey("title")) { "search.fields 缺 title" }
        }

        val regex = o.obj("regex")
        val dom = o.obj("dom")

        return SearchConfig(
            url = o.str("url")?.takeIf { it.isNotBlank() } ?: error("search.url 缺失"),
            method = (o.str("method") ?: "GET").uppercase(),
            params = o.map("params"),
            headers = o.map("headers"),
            raw = o.str("raw")?.toBooleanStrictOrNull() ?: false,
            limit = o.str("limit"),
            fields = fields,
            coverBase = o.str("coverBase"),
            listPath = if (mode == "json") o.str("listPath") else null,
            regexItems = regex?.str("items"),
            regexDotall = regex?.str("dotall")?.toBooleanStrictOrNull() ?: true,
            regexMultiLine = regex?.str("multiline")?.toBooleanStrictOrNull() ?: true,
            domItems = dom?.str("items"),
            sign = o.obj("sign")?.let { parseSign(it) },
            via = o.obj("via")?.let { parseVia(it) },
            retryFirstWord = o.str("retryFirstWord")?.toBooleanStrictOrNull() ?: false,
            extraFields = o.obj("extraFields")?.let { parseFields(it) }.orEmpty(),
            body = o.map("body"),
            contentType = o.str("contentType")?.takeIf { it.isNotBlank() },
            emptyOn = o.strOrList("emptyOn").mapNotNull { it.toIntOrNull() },
            retryOn = o.strOrList("retryOn").mapNotNull { it.toIntOrNull() },
            retryTimes = o.str("retryTimes")?.toIntOrNull() ?: 3,
            retryDelayMs = o.str("retryDelayMs")?.toLongOrNull() ?: 1500L,
            fallbacks = o.arr("fallbacks")?.mapNotNull { el ->
                val f = el as? JsonObject ?: return@mapNotNull null
                FallbackSpec(
                    params = f.map("params"),
                    body = f.map("body"),
                    min = f.str("min")?.toIntOrNull(),
                )
            }.orEmpty(),
            filter = o.obj("filter")?.let { f ->
                val p = f.str("path")?.takeIf { it.isNotBlank() } ?: return@let null
                FilterSpec(
                    path = p,
                    startsWith = f.str("startsWith")?.takeIf { it.isNotBlank() },
                    contains = f.str("contains")?.takeIf { it.isNotBlank() },
                    notContains = f.str("notContains")?.takeIf { it.isNotBlank() },
                    equals = f.str("equals")?.takeIf { it.isNotBlank() },
                )
            },
        )
    }

    private fun parseStream(o: JsonObject) = StreamConfig(
        url = o.str("url")?.takeIf { it.isNotBlank() },
        method = (o.str("method") ?: "GET").uppercase(),
        params = o.map("params"),
        headers = o.map("headers"),
        raw = o.str("raw")?.toBooleanStrictOrNull() ?: false,
        urlPath = o.str("urlPath"),
        match = o.strOrList("match"),
        join = o.str("join").orEmpty(),
        direct = o.str("direct"),
        tiers = o.arr("tiers")?.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val q = t.str("quality")
                ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                ?: Quality.EXHIGH
            Tier(
                params = t.map("params"),
                quality = q,
                format = t.str("format") ?: "mp3",
                urlPath = t.str("urlPath")?.takeIf { it.isNotBlank() },
                sizeFrom = t.str("sizeFrom")?.takeIf { it.isNotBlank() },
                formatFrom = t.str("formatFrom")?.takeIf { it.isNotBlank() },
            )
        }.orEmpty(),
        quality = o.str("quality")
            ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
            ?: Quality.EXHIGH,
        format = o.str("format") ?: "mp3",
        formatFromUrl = o.str("formatFromUrl")?.toBooleanStrictOrNull() ?: false,
        qualityFromUrl = o.str("qualityFromUrl")?.toBooleanStrictOrNull() ?: false,
        probe = o.str("probe")?.toBooleanStrictOrNull() ?: false,
        replace = o.pairs("replace"),
        playHeaders = o.map("playHeaders").ifEmpty { o.map("headers") },
        playHeadersOff = o.obj("playHeadersOff")?.entries?.mapNotNull { (host, v) ->
            val keys = (v as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            if (keys.isEmpty()) null else host to keys
        }?.toMap().orEmpty(),
        tryAllTiers = o.str("tryAllTiers")?.toBooleanStrictOrNull() ?: false,
        sign = o.obj("sign")?.let { parseSign(it) },
        formatFrom = o.str("formatFrom")?.takeIf { it.isNotBlank() },
        sizeFrom = o.str("sizeFrom")?.takeIf { it.isNotBlank() },
        qualityBy = o.arr("qualityBy")?.mapNotNull { el ->
            val q = el as? JsonObject ?: return@mapNotNull null
            val quality = q.str("quality")
                ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                ?: return@mapNotNull null
            val path = q.str("path") ?: return@mapNotNull null
            QualityRule(
                path = path,
                min = q.str("min")?.toLongOrNull(),
                equals = q.str("equals"),
                contains = q.str("contains")?.takeIf { it.isNotBlank() },
                quality = quality,
            )
        }.orEmpty(),
        body = o.map("body"),
        contentType = o.str("contentType")?.takeIf { it.isNotBlank() },
        prepare = o.obj("prepare")?.let { parseStep(it) },
        flow = o.arr("flow")?.mapNotNull { el ->
            val f = el as? JsonObject ?: return@mapNotNull null
            FlowStep(
                name = f.str("name")?.takeIf { it.isNotBlank() } ?: error("flow 每一步都要 name"),
                step = parseStep(f),
                poll = f.obj("poll")?.let { p ->
                    PollSpec(
                        path = p.str("path") ?: error("flow.poll 缺 path"),
                        until = p.str("until") ?: error("flow.poll 缺 until"),
                        times = p.str("times")?.toIntOrNull() ?: 5,
                        delayMs = p.str("delayMs")?.toLongOrNull() ?: 800L,
                    )
                },
            )
        }.orEmpty(),
        follow = o.str("follow")?.toBooleanStrictOrNull() ?: false,
        followNotHost = o.str("followNotHost")?.takeIf { it.isNotBlank() },
        live = o.obj("live")?.let { l ->
            LiveStream(
                prefix = l.str("prefix")?.takeIf { it.isNotBlank() } ?: "live:",
                url = l.str("url")?.takeIf { it.isNotBlank() } ?: error("stream.live 缺 url"),
                quality = l.str("quality")
                    ?.let { runCatching { Quality.valueOf(it.uppercase()) }.getOrNull() }
                    ?: Quality.STANDARD,
                format = l.str("format") ?: "mp3",
                headers = l.map("headers"),
            )
        },
    )

    /** `lyric` 段：两步。字段名写死，不搞「任意步数」——两步够用，三步开始就没人看得懂配置了 */
    private fun parseLyric(o: JsonObject): LyricConfig {
        // search 段可省（单请求歌词），download 段必须有
        val up = o.obj("search")
        val dl = o.obj("download") ?: error("lyric 缺 download 段")
        return LyricConfig(
            searchUrl = up?.str("url")?.takeIf { it.isNotBlank() },
            searchParams = up?.map("params").orEmpty(),
            searchHeaders = up?.map("headers").orEmpty(),
            listPath = up?.str("listPath")?.takeIf { it.isNotBlank() },
            idPath = up?.str("idPath") ?: "id",
            keyPath = up?.str("keyPath") ?: "accesskey",
            downloadUrl = dl.str("url")?.takeIf { it.isNotBlank() } ?: error("lyric.download.url 缺失"),
            downloadParams = dl.map("params"),
            downloadHeaders = dl.map("headers"),
            contentPath = dl.str("contentPath") ?: "content",
            base64 = dl.str("base64")?.toBooleanStrictOrNull() ?: false,
            mustContain = dl.str("mustContain") ?: "[0",
            downloadBody = dl.map("body"),
            downloadContentType = dl.str("contentType")?.takeIf { it.isNotBlank() },
            downloadSelector = dl.str("selector")?.takeIf { it.isNotBlank() },
        )
    }

    /** `boot` 段：一次请求 + 取哪些值 + 哪个值当 Cookie */
    private fun parseBoot(o: JsonObject): BootSpec {
        val step = parseStep(o.obj("step") ?: o)
        return BootSpec(
            step = step,
            cookie = o.str("cookie")?.takeIf { it.isNotBlank() },
            header = o.map("header"),
        )
    }

    /**
     * 一次前置请求。`boot` 允许把请求字段写在自己身上（省一层 `step`），
     * `stream.prepare` 直接就是这一坨。
     */
    private fun parseStep(o: JsonObject): StepSpec = StepSpec(
        url = o.str("url")?.takeIf { it.isNotBlank() } ?: error("step 缺 url"),
        method = (o.str("method") ?: "GET").uppercase(),
        params = o.map("params"),
        headers = o.map("headers"),
        body = o.map("body"),
        bodyJson = o.str("bodyJson")?.takeIf { it.isNotBlank() },
        contentType = o.str("contentType")?.takeIf { it.isNotBlank() },
        raw = o.str("raw")?.toBooleanStrictOrNull() ?: false,
        sign = o.obj("sign")?.let { parseSign(it) },
        take = o.obj("take")?.let { parseFields(it) }.orEmpty(),
        alt = o.strList("alt"),
        altBodies = o.strList("altBodies"),
    )

    /** `sign` 段：拼串规则 + 摘要算法 + 自检向量，没有第四样东西 */
    /**
     * `via`：借 WebView 的页面身份取数。
     *
     * `web` 和 `page` 两个键都收（前者是口语说法：走 web），但必须写一个 ——
     * 只写 match 不写页面，等于没地方去借身份，装载时报错比运行时空转好。
     */
    private fun parseVia(o: JsonObject): ViaSpec {
        val page = (o.str("web") ?: o.str("page"))?.trim().orEmpty()
        if (page.isEmpty()) error("via 缺 web（要先打开哪个页面）")
        val match = o.str("match")?.trim().orEmpty()
        if (match.isEmpty()) error("via 缺 match（页面发出的哪条请求）")
        return ViaSpec(
            page = page,
            match = match,
            waitMs = o.str("wait")?.toLongOrNull()?.coerceIn(2_000, 120_000) ?: 20_000L,
            cookieHost = o.str("cookieHost")?.takeIf { it.isNotBlank() },
            mobileUa = o.str("mobileUa")?.toBooleanStrictOrNull() ?: true,
            click = o.str("click")?.takeIf { it.isNotBlank() },
            native = o.str("native")?.toBooleanStrictOrNull() ?: true,
        )
    }

    private fun parseSign(o: JsonObject): SignSpec {
        val st = o.obj("selfTest")?.let { t ->
            SignTest(
                params = t.map("params"),
                expect = t.str("expect") ?: error("sign.selfTest 缺 expect"),
                path = t.str("path") ?: "/",
            )
        }
        val kind = o.str("kind")?.takeIf { it.isNotBlank() }?.lowercase()
        // 白名单：加算法就得到这里登记，而且要一起补齐执行分支 —— 别让配置写个陌生名字后静默不签
        if (kind != null && kind !in SIG_KINDS) {
            error("sign.kind 只认 $SIG_KINDS，写的是「$kind」")
        }
        return SignSpec(
            kind = kind,
            param = o.str("param") ?: "sign",
            algo = (o.str("algo") ?: "md5").lowercase(),
            input = o.str("input") ?: "\${paramsSorted}",
            salt = o.str("salt").orEmpty(),
            saltFirst = o.str("saltFirst")?.toBooleanStrictOrNull() ?: false,
            strip = o.str("strip"),
            charSort = o.str("charSort")?.toBooleanStrictOrNull() ?: false,
            upper = o.str("upper")?.toBooleanStrictOrNull() ?: false,
            add = o.map("add"),
            selfTest = st,
        )
    }

    /** 字段既可写成字符串（= 路径），也可写成对象 */
    private fun parseFields(o: JsonObject): Map<String, FieldRule> =
        o.entries.mapNotNull { (key, v) ->
            when (v) {
                is JsonPrimitive -> v.contentOrNull?.let { key to FieldRule(path = it) }
                is JsonObject -> key to FieldRule(
                    path = v.str("path"),
                    group = v.str("group")?.toIntOrNull(),
                    selector = v.str("selector"),
                    attr = v.str("attr"),
                    // `regex` 是 `pattern` 的别名：写 step 的 take 时，脑子里想的是「正则」而不是「模式」
                    pattern = v.str("pattern") ?: v.str("regex"),
                    join = v.str("join").orEmpty(),
                    prefix = v.str("prefix").orEmpty(),
                    suffix = v.str("suffix").orEmpty(),
                    trim = v.str("trim")?.toBooleanStrictOrNull() ?: true,
                    stripTags = v.str("stripTags")?.toBooleanStrictOrNull() ?: false,
                    before = v.str("before"),
                    replace = v.pairs("replace"),
                    // id / title 恒为必需，避免某个源漏写导致整条脏数据进列表
                    required = v.str("required")?.toBooleanStrictOrNull() ?: (key == "id" || key == "title"),
                    unit = v.str("unit"),
                    fixed = v.str("fixed"),
                    default = v.str("default"),
                    thenPath = v.str("thenPath")?.takeIf { it.isNotBlank() },
                    decode = v.str("decode")?.takeIf { it.isNotBlank() },
                    thenPattern = v.str("thenPattern")?.takeIf { it.isNotBlank() },
                )
                else -> null
            }
        }.toMap()

    /** 既能写一个字符串，也能写字符串数组 */
    private fun JsonObject.strOrList(k: String): List<String> =
        when (val v = this[k]) {
            is JsonPrimitive -> listOfNotNull(v.contentOrNull?.takeIf { it.isNotBlank() })
            is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() } }
            else -> emptyList()
        }

    private fun JsonObject.pairs(k: String): List<Pair<String, String>> =
        arr(k)?.mapNotNull { el ->
            val a = el as? JsonArray ?: return@mapNotNull null
            val from = (a.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val to = (a.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            from to to
        } ?: emptyList()
}

/** JSON 里的路径取值。不引第三方库，就这几行。 */
object JsonPath {

    /** `data.resultList` / `a.b[0].c` / `list[2]` / `artist[*].name`（整列，回一个数组） */
    fun pick(root: JsonElement, path: String): JsonElement? {
        val w = path.indexOf("[*]")
        if (w < 0) return pickOne(root, path)
        val head = path.substring(0, w).trim()
        val arr = (if (head.isEmpty()) root else pickOne(root, head)) as? JsonArray ?: return null
        val rest = path.substring(w + 3).trimStart('.')
        if (rest.isEmpty()) return arr
        return JsonArray(arr.mapNotNull { pick(it, rest) })
    }

    private fun pickOne(root: JsonElement, path: String): JsonElement? {
        var cur: JsonElement = root
        for (raw in path.split('.')) {
            val seg = raw.trim()
            if (seg.isEmpty()) continue
            val br = seg.indexOf('[')
            val key = if (br >= 0) seg.substring(0, br) else seg
            if (key.isNotEmpty()) {
                cur = (cur as? JsonObject)?.get(key) ?: return null
            }
            var pos = if (br >= 0) br else seg.length
            while (pos < seg.length) {
                val l = seg.indexOf('[', pos)
                if (l < 0) break
                val r = seg.indexOf(']', l)
                if (r < 0) return null
                val n = seg.substring(l + 1, r).trim().toIntOrNull() ?: return null
                cur = (cur as? JsonArray)?.getOrNull(n) ?: return null
                pos = r + 1
            }
        }
        return cur
    }

    /** 标量取值；`a|b|c` 依次试，返回第一个非空 */
    fun text(el: JsonElement, spec: String?): String? {
        if (spec.isNullOrBlank()) return null
        for (p in spec.split('|')) {
            val v = pick(el, p.trim()) as? JsonPrimitive ?: continue
            val s = v.contentOrNull
            if (!s.isNullOrBlank()) return s
        }
        return null
    }
}

private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
private fun JsonObject.arr(k: String): JsonArray? = this[k] as? JsonArray

private fun JsonObject.strList(k: String): List<String> =
    arr(k)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

private fun JsonObject.map(k: String): Map<String, String> =
    obj(k)?.entries
        ?.mapNotNull { (key, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { key to it } }
        ?.toMap()
        ?: emptyMap()
