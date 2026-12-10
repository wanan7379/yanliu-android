package com.yanchi.music.core.auth

/**
 * 「需登录才能用 / 登录能解锁更多」的源清单。
 *
 * 依据 musicdl 各源源码里 hard assert 的字段整理：网易云认 MUSIC_U、酷我认 kw_token、
 * 咪咕认会话 sid、B站认 SESSDATA、千千认 access_token、抖音认 sessionid、夸克认 __puus。
 * 登录走 App 内 WebView，登录完从 CookieManager 取对应域名 Cookie 存进 [CookieStore]。
 *
 * 境外源（Deezer / Spotify / TIDAL / Qobuz / SoundCloud / JOOX / MOOV / Suno）已整体移除，
 * 这里不再保留它们的登录项——取不到流的登录入口只会骗人。
 */
data class LoginSpec(
    val sourceId: String,
    val displayName: String,
    /** 打开的登录页 */
    val loginUrl: String,
    /** 取 Cookie 用的域名（通常与登录页同域） */
    val cookieHost: String,
    /** 判定「登录成功」的关键 Cookie 名；命中任一即存 */
    val requiredKeys: List<String>,
    /** 界面上提示用户要注意的地方 */
    val note: String = "",
    /**
     * true = 用桌面 UA。抖音/汽水这类「移动 UA 会被导去下载 App」的页必须用桌面，
     * 否则 Android WebView 拿到的是空壳导流页。
     */
    val desktopUa: Boolean = true,
    /** true = 这个源不登录也能用，登录只是解锁更高音质/更全曲库 */
    val optional: Boolean = false,
    /**
     * true = 按整页缩放（loadWithOverviewMode=true）。
     * 站点是「桌面版式、有宽屏布局」的（咪咕 PC 版 / Apple Music 登录页）时必须开，
     * 否则 1000+px 宽的版式被塞进 360 视口，表单框会被挤扁、输入框溢出容器。
     * 移动站或自带 viewport meta 的窄页保持 false。
     */
    val scaleToFit: Boolean = false,
    /**
     * 已登录时要打开的页（通常是首页）。配合 [probePath] 使用：
     * 懒人这类站的登录页不会自己检测登录态，永远停在那儿不跳转，
     * 所以由 App 先用 Cookie 打一次探针，登录了就开首页，没登录才开登录页。
     */
    val homeUrl: String? = null,
    /** 登录态探针的相对路径（GET [cookieHost] + 这个路径，响应里出现 nickname/userId 即视为已登录） */
    val probePath: String? = null,
    /**
     * true = 账号先登、解析器后接。夸克网盘属于这种：登录入口现在就要能用，
     * Cookie 先落地，解析链路接上就有数据。
     */
    val standalone: Boolean = false,
    /** 已登录那行字想说得更具体时填它（不填就按通用文案） */
    val loggedHint: String? = null,
)

object LoginSpecs {
    val all: List<LoginSpec> = listOf(
        LoginSpec(
            sourceId = "quark",
            displayName = "夸克网盘",
            loginUrl = "https://pan.quark.cn/",
            cookieHost = "https://pan.quark.cn",
            requiredKeys = listOf("__puus", "__uid", "b-user-id"),
            note = "扫码或手机号登录。Cookie 存在 quark.cn，解析接口 drive-pc.quark.cn 会共用这份登录态；" +
                "实测未登录时 path_list 返回 401 require login [guest]",
            standalone = true,
        ),
        LoginSpec(
            sourceId = "soda",
            displayName = "抖音",
            loginUrl = "https://www.douyin.com/",
            cookieHost = "https://www.douyin.com",
            requiredKeys = listOf("sessionid", "sessionid_ss", "sid_tt"),
            note = "这是抖音网页版登录，不是汽水：登进来是为了「发现页视频流 / 搜索视频」——" +
                "抖音接口要 a_bogus 签名，App 靠隐藏 WebView 在页面内现签（实测 tab/feed 返回 200、20 条 aweme）。" +
                "扫码或短信都行，取 sessionid/sessionid_ss/sid_tt",
            // 抖音不走 SourceRegistry（它不是一个能搜歌的 MusicSource），但登录口要放开：
            // 这份 Cookie 是给隐藏 WebView 里的抖音 feed 用的
            standalone = true,
            optional = true,
            loggedHint = "已登录 · 抖音视频流走这份 Cookie（页面内现签）",
        ),
        LoginSpec(
            sourceId = "lrts",
            displayName = "懒人听书",
            // m.lrts.me/login 实测 200，标题「登录 - 懒人听书官网」，手机号验证码登录
            loginUrl = "https://m.lrts.me/login",
            cookieHost = "https://m.lrts.me",
            // 站点那边登录页永远不跳转（没有"已登录就回首页"的逻辑），所以这里自己判断：
            // getUserInfo 回 nickname 就开首页，否则开登录页
            homeUrl = "https://m.lrts.me/",
            probePath = "ajax/getUserInfo",
            // 0.13.28 真机登录后落地的真实键名：Cookie 273 字符 3 个键 —— TDC_itoken / token / token.sig
            // 判登录只认 token + token.sig（TDC_itoken 是腾讯验证码的 itoken，游客态也可能有）
            requiredKeys = listOf("token", "token.sig"),
            note = "账号先登、解析器后接。/ajax/search 未登录一律 485「你好，需要登录才能继续使用此功能」；" +
                "搜索参数名是 keyWord（大写 W），实测登录后能返回书名/作者/集数。" +
                "这个入口打开的就是登录页，不代表掉线 —— 点保存后看「账号探针」那行，有昵称就是真登录",
            standalone = true,
            optional = true,
        ),
        LoginSpec(
            sourceId = "qianqian",
            displayName = "千千音乐",
            loginUrl = "https://music.91q.com/",
            cookieHost = "https://music.91q.com",
            requiredKeys = listOf("access_token"),
            note = "原 /login 路径已 404，从首页进登录；源码读 access_token 拼 authorization 头",
        ),
    )

    /** 已接入源里「有账号体系、登录能解锁更多」的，属于可选登录 */
    val optionalSpecs: List<LoginSpec> = listOf(
        LoginSpec(
            sourceId = "netease",
            displayName = "网易云音乐",
            // 桌面 UA + 移动 H5 登录页：m 页在桌面 UA 下也能出表单，桌面首页反而整片白
            loginUrl = "https://music.163.com/m/login",
            cookieHost = "https://music.163.com",
            requiredKeys = listOf("MUSIC_U"),
            note = "网页版扫码/手机号登录，取 MUSIC_U；登录后黑胶/VIP 曲目和更高码率才拿得到",
            optional = true,
        ),
        LoginSpec(
            sourceId = "kuwo",
            displayName = "酷我音乐",
            loginUrl = "https://www.kuwo.cn/",
            cookieHost = "https://www.kuwo.cn",
            requiredKeys = listOf("kw_token", "Hm_lvt_cdb524f42f0ce19b169a8071123a4797"),
            note = "网页版登录取 kw_token；登录后 320k/flac 才有机会",
            optional = true,
        ),
        LoginSpec(
            sourceId = "migu",
            displayName = "咪咕音乐",
            // 咪咕 v5 是 Vue3 + ES module 的单页应用：桌面 UA 下给 PC 版壳，
            // 在 WebView 里 DOM 有内容（标题、登录字样都在）但整屏画不出来，
            // 同一台机器系统浏览器用移动 UA 打开移动版乐库完全正常。
            // 所以这个源单独走移动 UA，破坏「默认桌面」的规则是有实测依据的。
            // 移动站 m.music.migu.cn 实测只给「打开 App 登录」的导流页，拿不到网页登录表单，
            // 所以必须回 PC 版 /v5。PC 版是 1200px 宽屏布局，用整页缩放才能整块塞进屏幕。
            loginUrl = "https://music.migu.cn/v5/",
            cookieHost = "https://music.migu.cn",
            // 实测（0.13.22 打出真实键名）：咪咕 v5 的登录态根本不存在
            // migu_music_sid / sid / UID 这三个键，那是照老接口写的假设值。
            // 真实凭据是：Cookie 里的 mg_auth_sid / migu-utoken-sessionid / pacmtoken，
            // localStorage 里的 mg_auth_utoken / mg_auth_uid / mg_auth_pid。
            requiredKeys = listOf("mg_auth_sid", "mg_auth_utoken", "migu-utoken-sessionid", "pacmtoken"),
            note = "走桌面版乐库（music.migu.cn）。移动站只给「打开 App」导流页，没有网页登录口。" +
                "登录只用于认账号：实测 h5 直链接口对匿名与登录返回同一个 128k MP3，无损要会员权益 + App 端加密接口",
            scaleToFit = true,
            optional = true,
        ),
        LoginSpec(
            sourceId = "bilibili",
            displayName = "B站",
            loginUrl = "https://passport.bilibili.com/login",
            cookieHost = "https://www.bilibili.com",
            requiredKeys = listOf("SESSDATA"),
            note = "扫码登录取 SESSDATA；登录后 1080P 音轨/大会员音频才拿得到",
            optional = true,
        ),
        LoginSpec(
            sourceId = "qq",
            displayName = "QQ音乐",
            loginUrl = "https://y.qq.com/",
            cookieHost = "https://y.qq.com",
            requiredKeys = listOf("qm_keyst", "qqmusic_key", "uin"),
            note = "搜索不用登录也能搜（官方 soso 接口），但取流必须登录：" +
                "官方 vkey 接口无登录态实测一律 500003/860100005。登录后取 qm_keyst 与 uin",
            optional = true,
        ),
        LoginSpec(
            sourceId = "itunes",
            displayName = "iTunes",
            // Apple Music 网页登录后 Cookie 里带 media-user-token（Music 用户令牌）。
            // 但要用它取正式曲目，还得配一个 Apple 签名的 developer JWT —— 那个只能由
            // Apple Developer 私钥签发，App 内造不出来。所以这里先把令牌落地，取流仍只有试听。
            loginUrl = "https://music.apple.com/cn/login",
            cookieHost = "https://music.apple.com",
            requiredKeys = listOf("media-user-token"),
            note = "Apple Music 网页登录，取 media-user-token。完整曲目还缺 Apple 签名的 developer token，" +
                "所以登录后仍以试听为主；令牌先存着，将来有条件再接",
            scaleToFit = true,
            optional = true,
        ),
    )

    fun byId(id: String): LoginSpec? = all.firstOrNull { it.sourceId == id }
        ?: optionalSpecs.firstOrNull { it.sourceId == id }

    /** 全部（必登 + 可选） */
    val every: List<LoginSpec> get() = all + optionalSpecs
}
