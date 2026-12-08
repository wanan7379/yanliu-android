package com.yanchi.music.core.auth

/**
 * 「需登录才能用」的源清单。
 *
 * 依据 musicdl 各源源码里 hard assert 的字段（deezer 要 arl、soundcloud 要 oauth_token、
 * tidal 要整组 session、qobuz 要 x-user-auth-token…），以及它们自己能给的登录页。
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
     * true = 用桌面 UA。抖音/汽水这类「移动 UA 会被导去下载 App」的页必须用桌面，
     * 否则 Android WebView 拿到的是空壳导流页。
     */
    val desktopUa: Boolean = true,
    /** true = 这个源不登录也能用，登录只是解锁更高音质/更全曲库 */
    val optional: Boolean = false,
)

object LoginSpecs {
    val all: List<LoginSpec> = listOf(
        LoginSpec(
            sourceId = "soda",
            displayName = "汽水音乐",
            loginUrl = "https://www.douyin.com/",
            cookieHost = "https://www.douyin.com",
            requiredKeys = listOf("sessionid", "sessionid_ss", "sid_tt"),
            note = "进抖音网页端点右上角登录（扫码/短信）；取 sessionid。qishui 官网那个是宣传页，没有登录口",
        ),
        LoginSpec(
            sourceId = "deezer",
            displayName = "Deezer",
            loginUrl = "https://www.deezer.com/login",
            cookieHost = "https://www.deezer.com",
            requiredKeys = listOf("arl"),
            note = "需 Premium 账号，musicdl 只认 arl 这个 Cookie",
        ),
        LoginSpec(
            sourceId = "soundcloud",
            displayName = "SoundCloud",
            loginUrl = "https://soundcloud.com/signin",
            cookieHost = "https://soundcloud.com",
            requiredKeys = listOf("oauth_token"),
            note = "需 Go+ 账号才有完整流；musicdl 读 oauth_token",
        ),
        LoginSpec(
            sourceId = "tidal",
            displayName = "TIDAL",
            loginUrl = "https://listen.tidal.com/login",
            cookieHost = "https://tidal.com",
            requiredKeys = listOf("sessionId", "countryCode", "userId"),
            note = "要整组 session Cookie，单条不够",
        ),
        LoginSpec(
            sourceId = "spotify",
            displayName = "Spotify",
            loginUrl = "https://accounts.spotify.com/en/login",
            cookieHost = "https://open.spotify.com",
            requiredKeys = listOf("sp_dc", "sp_t"),
            note = "登录后 sp_dc 是解析播放的关键；非 Premium 只到试听",
        ),
        LoginSpec(
            sourceId = "suno",
            displayName = "Suno",
            loginUrl = "https://suno.com/",
            cookieHost = "https://suno.com",
            requiredKeys = listOf("__client", "auth_token", "sessionid"),
            note = "读站点会话 Cookie 拿 auth_token",
        ),
        LoginSpec(
            sourceId = "qobuz",
            displayName = "Qobuz",
            loginUrl = "https://play.qobuz.com/login",
            cookieHost = "https://play.qobuz.com",
            requiredKeys = listOf("x-user-auth-token", "user_auth_token"),
            note = "token 常存在 localStorage 而非 Cookie，可能需手动粘贴",
        ),
        LoginSpec(
            sourceId = "joox",
            displayName = "JOOX",
            loginUrl = "https://www.joox.com/",
            cookieHost = "https://www.joox.com",
            requiredKeys = listOf("wmid", "session_key", "auth_info"),
            note = "港区账号，取整组登录态",
        ),
        LoginSpec(
            sourceId = "qianqian",
            displayName = "千千音乐",
            loginUrl = "https://music.91q.com/",
            cookieHost = "https://music.91q.com",
            requiredKeys = listOf("access_token"),
            note = "原 /login 路径已 404，从首页进登录；源码读 access_token 拼 authorization 头",
        ),
        LoginSpec(
            sourceId = "moov",
            displayName = "MOOV",
            loginUrl = "https://moov.hk/",
            cookieHost = "https://moov.hk",
            requiredKeys = listOf("token", "session"),
            note = "取流是 HLS，还要服务端抽音，链路最重",
        ),
    )

    /** 已接入源里「有账号体系、登录能解锁更多」的，属于可选登录 */
    val optionalSpecs: List<LoginSpec> = listOf(
        LoginSpec(
            sourceId = "netease",
            displayName = "网易云音乐",
            // 桌面版首页在 WebView 里主体渲染不出来（实测白屏），换移动端 H5 登录页
            loginUrl = "https://music.163.com/m/login",
            cookieHost = "https://music.163.com",
            requiredKeys = listOf("MUSIC_U"),
            note = "网页版扫码/手机号登录，取 MUSIC_U；登录后黑胶/VIP 曲目和更高码率才拿得到",
            desktopUa = false,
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
            loginUrl = "https://music.migu.cn/v3",
            cookieHost = "https://music.migu.cn",
            requiredKeys = listOf("migu_music_sid", "sid", "UID"),
            note = "网页版登录，取咪咕会话 Cookie；登录后无损/高码率可用",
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
    )

    fun byId(id: String): LoginSpec? = all.firstOrNull { it.sourceId == id }
        ?: optionalSpecs.firstOrNull { it.sourceId == id }

    /** 全部（必登 + 可选） */
    val every: List<LoginSpec> get() = all + optionalSpecs
}
