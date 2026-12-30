package com.yanchi.music.core.auth

/**
 * 「需登录才能用 / 登录能解锁更多」的源清单。
 *
 * 依据各源源码里 hard assert 的字段整理：网易云认 MUSIC_U、酷我认 kw_token、
 * 咪咕认 mg_auth_sid、B站认 SESSDATA、千千认 access_token、抖音认 sessionid、夸克认 __puus。
 * 登录走 App 内 WebView，登录完从 CookieManager 取对应域名 Cookie 存进 [CookieStore]。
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
     * true = 用桌面 UA。抖音这类「移动 UA 会被导去下载 App」的页必须用桌面，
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
     * 有些站的登录页不会自己检测登录态，永远停在那儿不跳转。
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

    // ==== 站点特例开关（不让屏幕里出现 `if (sourceId == "…")`）====

    /**
     * 登录表单被站点塞进一个看不见的跨域 iframe 时（咪咕容器实测只有 37px 高），
     * 把 iframe 提到 body 顶层居中摆好。不能改成整页打开：那个 iframe 靠
     * `window.parent.postMessage` 把 token 交回来，整页打开时 parent === self，token 没人接。
     */
    val promoteIframe: Boolean = false,

    /**
     * 登录按钮是 `div.login` + onClick、且 PC 版式缩进手机宽后只剩二十几像素（咪咕）时，
     * 直接调它的 `click()`，不做触摸。
     */
    val tapLoginInPage: Boolean = false,

    /**
     * 主文档请求的域名命中这个子串才删 `viewport` meta。
     * 桌面版式站点自带 `width=device-width`，WebView 会按 360 排版、把 1200px 的版式压成 0 高；
     * 在 onPageFinished 里摘太晚，只能改响应体。只对主站删，passport 页要留自己的 viewport。
     */
    val rewriteViewportHost: String? = null,

    /**
     * 命中这些子串的请求 URL 就是「页面运行时拼出来的媒体直链」，记下来供解析器用
     * （懒人听书的 m4a/mp3 都在页面 bundle 里现拼，HTML 里查不到）。
     */
    val mediaUrlPatterns: List<String> = emptyList(),

    /**
     * 保存后要不要顺便验一次账号（懒人：getUserInfo 回昵称才算真登录）。
     * 探针实现放在 `core/auth/LrtsProbe.kt`。
     */
    val postSaveAccountProbe: Boolean = false,
)

object LoginSpecs {
    const val DOUYIN_ID = "soda"

    val all: List<LoginSpec> = listOf(
        LoginSpec(
            sourceId = "quark",
            displayName = "夸克网盘",
            loginUrl = "https://pan.quark.cn/",
            cookieHost = "https://pan.quark.cn",
            requiredKeys = listOf("__puus", "__uid", "b-user-id"),
            note = "扫码或手机号登录。Cookie 存在 quark.cn，解析接口 drive-pc.quark.cn 共用这份登录态；" +
                "未登录时 path_list 返回 401 require login [guest]",
            standalone = true,
        ),
        LoginSpec(
            sourceId = DOUYIN_ID,
            displayName = "抖音",
            // 起始页用首页；未登录时抖音会自己 302 到 /jingxuan（站点行为，App 不拦），
            // 点「登录」弹出的面板与 /follow 入口是同一个，扫码/验证码/密码三条路都在。
            loginUrl = "https://www.douyin.com/",
            cookieHost = "https://www.douyin.com",
            requiredKeys = listOf("sessionid", "sessionid_ss", "sid_tt"),
            note = "这是抖音网页版登录，不是汽水：登进来是为了「发现页视频流 / 搜索视频」——" +
                "抖音接口要 a_bogus 签名，App 靠隐藏 WebView 在页面内现签。" +
                "扫码或短信都行，取 sessionid/sessionid_ss/sid_tt",
            standalone = false,
            optional = true,
            loggedHint = "已登录 · 抖音视频流用这份 Cookie（页面内现签）",
        ),
        LoginSpec(
            sourceId = "lrts",
            displayName = "懒人听书",
            loginUrl = "https://m.lrts.me/login",
            cookieHost = "https://m.lrts.me",
            // 站点登录页永远不跳转，所以自己判断：getUserInfo 回 nickname 就开首页
            homeUrl = "https://m.lrts.me/",
            probePath = "ajax/getUserInfo",
            // 真机登录后落地的键名：TDC_itoken / token / token.sig。
            // 只认 token + token.sig（TDC_itoken 是腾讯验证码的 itoken，游客态也可能有）
            requiredKeys = listOf("token", "token.sig"),
            mediaUrlPatterns = listOf(".m4a", ".mp3", "audio.lrts", "audiostream"),
            postSaveAccountProbe = true,
            note = "账号先登、解析器后接。/ajax/search 未登录一律 485「你好，需要登录才能继续使用此功能」；" +
                "搜索参数名是 keyWord（大写 W），登录后能返回书名/作者/集数。" +
                "这个入口打开的就是登录页，不代表掉线 —— 点保存后看「账号探针」那行，有昵称就是真登录",
            standalone = false,
            optional = true,
            loggedHint = "已登录 · 有声书搜索 / 章节 / 直链可用（芒果验证码只影响全集目录）",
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
            requiredKeys = listOf("kw_token", "userid", "sid"),
            note = "网页版登录取 kw_token；登录后 320k/flac 才有机会",
            optional = true,
        ),
        LoginSpec(
            sourceId = "migu",
            displayName = "咪咕音乐",
            // 咪咕 v5 是 Vue3 单页应用：桌面 UA 下 DOM 有内容但整屏画不出来，同一台机器
            // 用移动 UA 打开移动版乐库正常；而移动站只给「打开 App 登录」导流页，拿不到表单。
            // 所以这个源单独走移动 UA + 回 PC 版 /v5，靠整页缩放把 1200px 版式塞进屏幕。
            loginUrl = "https://music.migu.cn/v5/",
            cookieHost = "https://music.migu.cn",
            // 真实凭据：Cookie 里的 mg_auth_sid / migu-utoken-sessionid / pacmtoken，
            // localStorage 里的 mg_auth_utoken / mg_auth_uid / mg_auth_pid。
            // 老接口那个 migu_music_sid / sid / UID 是照文档写的假设值，v5 并不存在。
            requiredKeys = listOf("mg_auth_sid", "mg_auth_utoken", "migu-utoken-sessionid", "pacmtoken"),
            promoteIframe = true,
            tapLoginInPage = true,
            rewriteViewportHost = "music.migu.cn",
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
            sourceId = "gequbao",
            displayName = "歌曲宝",
            // 首页右上「登录」直接进这个会员登录页（账号/邮箱+密码）
            loginUrl = "https://www.gequbao.com/member/auth/login",
            cookieHost = "https://www.gequbao.com",
            requiredKeys = listOf("remember_web_*"),
            note = "账号/邮箱登录，Cookie 整串落地",
            optional = true,
        ),
        LoginSpec(
            sourceId = "fangpi",
            displayName = "放屁网",
            loginUrl = "https://www.fangpiw.com/member/auth/login",
            cookieHost = "https://www.fangpiw.com",
            requiredKeys = listOf("remember_web_*"),
            note = "账号/邮箱登录，Cookie 整串落地",
            optional = true,
        ),
        LoginSpec(
            sourceId = "fivesing",
            displayName = "5sing",
            loginUrl = "https://5sing.kugou.com/index.html",
            cookieHost = "https://5sing.kugou.com",
            requiredKeys = listOf("kg_login", "KuGoo"),
            note = "首页右上角「登录」，扫码或账号登录，Cookie 整串落地",
            optional = true,
        ),
        LoginSpec(
            sourceId = "lizhi",
            displayName = "荔枝FM",
            loginUrl = "https://nj.lizhi.fm/static/login/#",
            cookieHost = "https://nj.lizhi.fm",
            requiredKeys = emptyList(),
            note = "扫码登录页（荔枝 App 扫）。Cookie 落 nj.lizhi.fm，取流的 lizhi.fm 接口走同二级域兜底",
            optional = true,
        ),
        LoginSpec(
            sourceId = "qingting",
            displayName = "蜻蜓FM",
            loginUrl = "https://www.qtfm.cn/",
            cookieHost = "https://www.qtfm.cn",
            requiredKeys = listOf("qr_skey", "qingting_id"),
            note = "首页右上角「登录」，扫码/手机号，Cookie 整串落地",
            optional = true,
        ),
        LoginSpec(
            sourceId = "kugou",
            displayName = "酷狗音乐",
            // /login 已 404（会弹回首页），登录入口是首页右上角那个「登录」弹层
            loginUrl = "https://www.kugou.com/",
            homeUrl = "https://www.kugou.com/",
            cookieHost = "https://www.kugou.com",
            // 不严格校验键名：酷狗网页登录写下的键名不固定，先按「整串落地、非空即登录」处理
            requiredKeys = listOf("kg_login", "KuGoo", "KugooID"),
            note = "点页面右上角「登录」，在网页里扫码/手机号登一次。" +
                "注意 WebView 和手机浏览器不共享 Cookie——浏览器里登过这里不算，要在这一页里登",
            optional = true,
        ),
        LoginSpec(
            sourceId = "ximalaya",
            displayName = "喜马拉雅",
            // 实测能用的入口是主页：右上角「未登录」点开就是二维码登录层。
            // passport 子域那页在部分环境下只剩底图，别用
            loginUrl = "https://www.ximalaya.com/",
            cookieHost = "https://www.ximalaya.com",
            requiredKeys = listOf("1&_token"),
            note = "点右上角「未登录」，弹层里选二维码，用喜马拉雅 App 扫。" +
                "源码里 ret=50 就是「未登录」——付费/会员音频必须带账号 Cookie 才给",
            optional = true,
        ),
        // ---- 直播源 ----
        // 这两家登录换不来取流（虎牙 profileRoom 与斗鱼列表都能裸取），
        // 登录只影响发言、高清档位与关注列表，所以放 optional。
        LoginSpec(
            sourceId = "huya",
            displayName = "虎牙直播",
            // 首页在桌面 UA 下把登录做成弹层，WebView 里常被拦；/login 是独立整页，表单能输
            loginUrl = "https://www.huya.com/login",
            cookieHost = "https://www.huya.com",
            // 虎牙登录态键名没有官方口径，这几个做「尽量识别」；
            // 一个都没命中也不挡保存：登录页底部「保存」会把该域 Cookie 全量落地
            requiredKeys = listOf("udb_uid", "udb_nick", "udb_passport", "yyuid", "hy_auth"),
            note = "手机号/QQ/微信都能登。不登录也能看直播，登录只解锁发言与部分高清档位",
            optional = true,
        ),
        LoginSpec(
            sourceId = "douyu",
            displayName = "斗鱼直播",
            loginUrl = "https://www.douyu.com/member/login",
            cookieHost = "https://www.douyu.com",
            requiredKeys = listOf("acf_uid", "acf_auth", "acf_stk", "dy_auth", "acf_nick"),
            note = "扫码 / 手机号 / 密码都行。不登录也能看列表与网页直播；" +
                "取流接通后登录才可能给到更高档位",
            optional = true,
        ),
    )

    fun byId(id: String): LoginSpec? = all.firstOrNull { it.sourceId == id }
        ?: optionalSpecs.firstOrNull { it.sourceId == id }

    /**
     * 没配登录 spec 的源，为什么没有。每条都是抓首页/登录页实测的结论，
     * 不用一句「免登录」把「站里真没账号」和「站点打不开」混成一回事。
     */
    private val noLoginNotes = mapOf(
        "buguyy" to "免登录 · 纯下载站，站内无账号",
        "fivesong_quark" to "站内无账号 · 取流要登录夸克网盘（分享链接要转存到自己盘才能拿直链）",
        "kkws" to "站内无账号 · 取流要登录夸克网盘（分享链接要转存到自己盘才能拿直链）",
        "leedodo" to "免登录 · 乐多多轻音乐，无账号",
        "mitu" to "免登录 · 米兔音乐，无账号",
        "heishan" to "站内无账号 · 取流要登录夸克网盘（分享链接要转存到自己盘才能拿直链）",
        "yinyuedao" to "站内无账号 · 取流要登录夸克网盘（分享链接要转存到自己盘才能拿直链）",
        "yinyueku" to "免登录 · 音乐库，无账号",
        "htqyy" to "免登录 · 好听轻音乐，无账号",
        "bodian" to "免登录 · 波点只有下载页壳，网页端没有账号入口",
        "jbsou" to "免登录 · 煎饼搜是聚合搜索，页面只有加载壳，无用户账号",
        "xiageba" to "站内无账号 · 取流要登录夸克网盘（聚合搜索给的是分享链接）",
        "xmfwav" to "免登录 · 站内无账号。手机端实测能搜到结果（周杰伦晴天 1 条）；服务器直连会被它的 HTTP/2 实现拒掉，所以上游偶发取流失败",
    )

    fun noLoginNote(sourceId: String): String? = noLoginNotes[sourceId]

    /** 全部（必登 + 可选） */
    val every: List<LoginSpec> get() = all + optionalSpecs
}
