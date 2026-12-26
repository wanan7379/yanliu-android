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
 * 取流那一段的配置模型：`stream` 段怎么走、`boot` 怎么引导、流程步骤和轮询长什么样。
 *
 * 从 `SourceConfig.kt` 拆出来的第一份。这几张表是同一件事的不同层（一次请求 / 多步流程 /
 * 轮询等结果 / 先引导拿 Cookie），互相引用，放一起才读得懂。
 */
/**
 * 取可播放直链。三选一：
 * - **direct**：不发请求，直接按模板拼（直链可由 id 与固定路径拼出）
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
    /** 这条取流请求要不要挂登录态 Cookie，语义见 [SearchConfig.cookie]。默认要 */
    val cookie: Boolean = true,
    val urlPath: String?,
    /**
     * 候选取值路径：按顺序试，取第一个非空。
     *
     * 喜马拉雅一份 JSON 里同时给 `play_path_64` / `play_path_32` / `play_path`，
     * 付费集前两个是空串、只有 `play_path` 可能有值。单个 `urlPath` 表达不了这种退化，
     * 而用 tiers 表达会让同一份响应被请求三次。给了它就以它为准，`urlPath` 不看。
     */
    val urlPaths: List<String> = emptyList(),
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
