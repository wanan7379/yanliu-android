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

    fun byId(id: String): LoginSpec? = all.firstOrNull { it.sourceId == id }
}
