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
 * - **json**：结果在某个数组里（酷我、咪咕这类）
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
    /** 音乐人页（热门歌曲 + 简介 + 专辑）。不写 = 这个源没有这一页 */
    val artist: ArtistSpec? = null,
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
     * 请求体加密。注册表里的名字，见 [Codecs] 与 [Codec.encode]。
     *
     * 有些站「不加密请求体就不给数据」（网易云 eapi 把整段 JSON 变成 `params=<十六进制>`），
     * 这种变换与 [decode] 一样属于站点知识，所以同一张表注册，配置只写一行名字。
     */
    val encode: String? = null,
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
    /**
     * 这个源自己的「榜」：热歌 / TOP500 / 飙升榜 / 新歌榜……
     *
     * 热歌与推荐以前只有网易云一家（`HotSongs` + `Recommend` 写死了 `music.163.com`），
     * 别的平台明明有自己的榜，用户也只能听到网易云那一批。这里把「榜」变成配置：
     * 一个 chart 就是一段 `search` 式的取数描述，`ChartHub` 会按源轮转混合，
     * 播放时仍旧走该源自己的取流，所以不同平台的歌不会互相将就。
     *
     * 不写 = 这个源没有榜可以贡献，聚合时自动跳过。
     */
    val charts: List<ChartSpec> = emptyList(),
    /**
     * 「测一下」这个源用哪个词、给多少预算。不写就用类别默认（音源给歌名、听书站给书名、9 秒）。
     *
     * 这两个参数以前写死在内容源页的 `when (id)` 里；现在跟着源一起声明，
     * 加一个更慢、或者要用书名去试的新源，界面不用改。
     */
    val probeKeyword: String = "",
    val probeBudgetMs: Long = 0L,
) {

    fun spec(): SourceSpec = SourceSpec(
        id = id,
        displayName = displayName,
        kinds = kinds,
        group = group,
        note = note,
        login = login,
        probeKeyword = probeKeyword,
        probeBudgetMs = probeBudgetMs,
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
    /** 不取值，直接写死。只给试听片段的源就用它把时长照实写死000，不拿整曲时长骗进度条 */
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
     * 请求体加密。注册表里的名字，见 [Codecs] 与 [Codec.encode]。
     *
     * 有些站「不加密请求体就不给数据」（网易云 eapi 把整段 JSON 变成 `params=<十六进制>`），
     * 这种变换与 [decode] 一样属于站点知识，所以同一张表注册，配置只写一行名字。
     */
    val encode: String? = null,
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


/**
 * 一个「榜」：只比 [SearchConfig] 多一个给人看的名字。
 *
 * 为什么复用 `search` 那套而不是另造模型：榜单响应就是「一个数组 + 一堆字段」，
 * 和搜索同形；复用意味着 `listPath`/`fields`/`extraFields`/`params` 这些能力
 * （多组同构数组、`${size}`/`${page1}` 变量、翻页、补搜）在榜单一栏直接可用，
 * 不用为榜单再实现一遍取数、再踩一遍同样的坑。
 */
data class ChartSpec(
    /** 榜的标识，写 `"8888"` / `"top500"` 都行，只要本源内唯一 */
    val id: String,
    /** 界面与日志里显示的名字 */
    val name: String,
    /** 取数描述：`url`/`params`/`listPath`/`fields`/`extraFields` 等，和 `search` 段同构 */
    val search: SearchConfig,
)

/**
 * 音乐人页的配置（`artist` 段）：两到三次请求，各自还是 `search` 那套写法。
 *
 * 为什么不是「一个 url 加一堆字段」：音乐人页的响应天然是两份——主体（名字/简介/计数）
 * 里带一份热门歌曲，专辑挂在另一个接口上。硬塞进一个请求就得写死某个站的 JSON 结构，
 * 换个站全废。三段分开写，各用 `listPath` / `fields`，等于把这一页变成三张表。
 *
 * ```json
 * "artist": {
 *   "info": { "url": "…/singer/info", "params": {"singerid": "${id}"},
 *             "path": "data",
 *             "fields": { "name": "singername", "cover": …, "brief": "profile",
 *                         "songCount": "songcount", "albumCount": "albumcount" } },
 *   "songs":  { "url": "…/singer/song", "params": {"singerid": "${id}"},
 *               "listPath": "data.info", "fields": {"id": …, "title": …} },
 *   "albums": { "url": "…/singer/album", "listPath": "data.info",
 *               "fields": {"id": "albumid", "name": "albumname"} }
 * }
 * ```
 *
 * 变量：`${id}` 是这个音乐人的裸 id（`enabledMusicSites` 里那个源自己的 id 形态）。
 */
data class ArtistSpec(
    /** 主体：名字/简介/计数。`path` 指向主体对象，字段相对它取值 */
    val info: SearchConfig,
    val infoPath: String? = null,
    /** 热门歌曲：和 `search` 完全同形，产 `Song`（所以能直接进播放队列） */
    val songs: SearchConfig,
    /** 专辑墙：可选。不复用 `albums` 段——那一层是按内容类别分的，音乐人页没有类别 */
    val albums: SearchConfig? = null,
)
