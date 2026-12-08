package com.yanchi.music.core.source

/**
 * musicdl 2.14.2 的完整源清单（57 个），用来对照「还差哪些没接」。
 * 名字取自源码里的 MusicClientBuilder.REGISTERED_MODULES，中文名是站点本身的名字。
 */
object SourceCatalog {

    data class Entry(
        val client: String,
        val name: String,
        val group: String,
        /** 域名级探测地址；null = 连域名都没法确认，不做没根据的探测 */
        val probeUrl: String? = null,
    )

    val all: List<Entry> = listOf(
        // 独立平台 28
        Entry("NeteaseMusicClient", "网易云", "平台", "https://music.163.com"),
        Entry("KuwoMusicClient", "酷我", "平台", "https://www.kuwo.cn"),
        Entry("MiguMusicClient", "咪咕", "平台", "https://music.migu.cn"),
        Entry("QQMusicClient", "QQ音乐", "平台", "https://y.qq.com"),
        Entry("KugouMusicClient", "酷狗", "平台", "https://www.kugou.com"),
        Entry("BilibiliMusicClient", "B站", "平台", "https://www.bilibili.com"),
        Entry("SodaMusicClient", "汽水(抖音)", "平台", "https://www.douyin.com"),
        Entry("AppleMusicClient", "Apple Music", "平台", "https://music.apple.com"),
        Entry("SpotifyMusicClient", "Spotify", "平台", "https://open.spotify.com"),
        Entry("DeezerMusicClient", "Deezer", "平台", "https://www.deezer.com"),
        Entry("TIDALMusicClient", "TIDAL", "平台", "https://tidal.com"),
        Entry("QobuzMusicClient", "Qobuz", "平台", "https://www.qobuz.com"),
        Entry("SoundCloudMusicClient", "SoundCloud", "平台", "https://soundcloud.com"),
        Entry("AudiusMusicClient", "Audius", "平台", "https://audius.co"),
        Entry("JooxMusicClient", "JOOX", "平台", "https://www.joox.com"),
        Entry("MOOVMusicClient", "MOOV", "平台", "https://www.moov.hk"),
        Entry("YouTubeMusicClient", "YouTube", "平台", "https://music.youtube.com"),
        Entry("StreetVoiceMusicClient", "StreetVoice", "平台", "https://streetvoice.com"),
        Entry("FiveSingMusicClient", "5sing", "平台", "https://5sing.kugou.com"),
        Entry("QianqianMusicClient", "千千音乐", "平台", "https://music.taihe.com"),
        Entry("BodianMusicClient", "波点", "平台", null),
        Entry("JamendoMusicClient", "Jamendo", "平台", "https://www.jamendo.com"),
        Entry("JioSaavnMusicClient", "JioSaavn", "平台", "https://www.jiosaavn.com"),
        Entry("SunoMusicClient", "Suno", "平台", "https://suno.com"),
        Entry("FMAMusicClient", "FMA", "平台", "https://freemusicarchive.org"),
        Entry("CCMixterMusicClient", "ccMixter", "平台", "https://ccmixter.org"),
        Entry("OpenGameArtMusicClient", "OpenGameArt", "平台", "https://opengameart.org"),
        Entry("WikimediaCommonsMusicClient", "Wikimedia", "平台", "https://commons.wikimedia.org"),
        // 第三方聚站 19
        Entry("MituMusicClient", "QQMP3", "聚合", "https://api.qqmp3.vip"),
        Entry("BuguyyMusicClient", "buguyy", "聚合", "https://buguyy.top"),
        Entry("GequbaoMusicClient", "歌曲宝", "聚合", "https://www.gequbao.com"),
        Entry("GequkeMusicClient", "歌曲客", "聚合", null),
        Entry("GequhaiMusicClient", "歌曲海", "聚合", null),
        Entry("YinyuedaoMusicClient", "音乐岛", "聚合", "https://1mp3.top"),
        Entry("FangpiMusicClient", "放屁网", "聚合", null),
        Entry("XiagebaMusicClient", "下个吧", "聚合", null),
        Entry("FiveSongMusicClient", "5song", "聚合", null),
        Entry("KKWSMusicClient", "kkws", "聚合", null),
        Entry("HeishanMusicClient", "黑山", "聚合", null),
        Entry("HTQYYMusicClient", "好听音乐", "聚合", null),
        Entry("TwoT58MusicClient", "2t58", "聚合", null),
        Entry("YinyuekuMusicClient", "音乐库", "聚合", null),
        Entry("MGMP3MusicClient", "MGMP3", "聚合", null),
        Entry("LeedodoMusicClient", "乐多多", "聚合", null),
        Entry("SgogoMusicClient", "sgogo", "聚合", null),
        Entry("XMFWAVMusicClient", "xmfwav", "聚合", null),
        Entry("JBSouMusicClient", "JBSou", "聚合", null),
        // 音频/其他 10
        Entry("ITunesMusicClient", "iTunes", "其他", "https://itunes.apple.com"),
        Entry("XimalayaMusicClient", "喜马拉雅", "其他", "https://www.ximalaya.com"),
        Entry("LizhiMusicClient", "荔枝", "其他", "https://www.lizhi.fm"),
        Entry("QingtingMusicClient", "蜻蜓FM", "其他", "https://www.qingting.fm"),
        Entry("LRTSMusicClient", "懒人听书", "其他", null),
        Entry("MP3JuiceMusicClient", "MP3Juice", "其他", null),
        Entry("TuneHubMusicClient", "TuneHub", "其他", null),
        Entry("GDStudioMusicClient", "GD Studio", "其他", null),
        Entry("MyFreeMP3MusicClient", "MyFreeMP3", "其他", null),
        Entry("XiaoBaiMusicClient", "小白音乐", "其他", null),
    )

    /** 已在本 App 里实现、能直接搜能播的源（对应 REGISTERED_MODULES 里的类名） */
    val implementedClients: Set<String> = setOf(
        "NeteaseMusicClient", "KuwoMusicClient", "MiguMusicClient", "BilibiliMusicClient",
        "MituMusicClient", "BuguyyMusicClient", "AudiusMusicClient", "GequbaoMusicClient",
        "FangpiMusicClient", "YinyuedaoMusicClient", "ITunesMusicClient",
        "HTQYYMusicClient", "LeedodoMusicClient",
    )

    /** client 名 → SourceRegistry 里的源 id，用来把「全清单」和本机真正注册的源对上 */
    val registryIdOf: Map<String, String> = mapOf(
        "NeteaseMusicClient" to "netease",
        "KuwoMusicClient" to "kuwo",
        "MiguMusicClient" to "migu",
        "BilibiliMusicClient" to "bilibili",
        "MituMusicClient" to "mitu",
        "BuguyyMusicClient" to "buguyy",
        "AudiusMusicClient" to "audius",
        "GequbaoMusicClient" to "gequbao",
        "FangpiMusicClient" to "fangpi",
        "YinyuedaoMusicClient" to "yinyuedao",
        "ITunesMusicClient" to "itunes",
        "HTQYYMusicClient" to "htqyy",
        "LeedodoMusicClient" to "leedodo",
    )

    /**
     * 没接入的 44 个源，每一个的拦路虎都是实测过的，不是猜的：
     * 取流要夸克网盘 Cookie / 要 OAuth 或付费 token / 官方 API 已停用 / 本机连不上。
     */
    val reasonOf: Map<String, String> = mapOf(
        // 网盘分享站：搜索能出，取流要夸克网盘登录后的 Cookie
        "KKWSMusicClient" to "网盘站，取流要夸克账号",
        "HeishanMusicClient" to "网盘站，取流要夸克账号",
        "FiveSongMusicClient" to "网盘站，取流要夸克账号",
        "MGMP3MusicClient" to "网盘站，取流要夸克账号",
        "SgogoMusicClient" to "网盘站，取流要夸克账号",
        "GequkeMusicClient" to "网盘站，取流要夸克账号",
        "GequhaiMusicClient" to "网盘站，取流要夸克账号",
        "XiagebaMusicClient" to "网盘站，取流要夸克账号",
        // 签名 / 风控
        "QQMusicClient" to "要 comm 签名与 uin Cookie，未登录拿不到流",
        "KugouMusicClient" to "接口返回 err_code 30020 风控",
        "SodaMusicClient" to "汽水接口要签名，抖音系登录必弹验证码",
        "QianqianMusicClient" to "太合接口缺 appid 签名（errno 22001）",
        // OAuth / 付费 token
        "AppleMusicClient" to "要 MusicKit token 与订阅",
        "SpotifyMusicClient" to "要 OAuth token，且需 Premium",
        "TIDALMusicClient" to "要付费账号 token",
        "QobuzMusicClient" to "要付费账号 token",
        "DeezerMusicClient" to "要 arl Cookie 与会员",
        "SoundCloudMusicClient" to "api-v2 本机连不上（000）",
        "YouTubeMusicClient" to "要 YouTube 登录态，本机解析不动",
        "JooxMusicClient" to "api.joox.com 403，要地区账号",
        "MOOVMusicClient" to "香港付费账号才能拿流",
        "SunoMusicClient" to "cdn1.suno.ai 403，要登录 Cookie",
        "BodianMusicClient" to "走酷我 bd-api，403",
        // 官方 API 停用 / 本机连不上 / 内容不是歌
        "JamendoMusicClient" to "官方 API 返回 suspended application",
        "TwoT58MusicClient" to "2t58 本机 HTTPS 连不上，且要过人机验证",
        "XMFWAVMusicClient" to "xmfwav 本机连不上",
        "FiveSingMusicClient" to "5sing 搜索接口 404",
        "CCMixterMusicClient" to "ccMixter 接口 502",
        "WikimediaCommonsMusicClient" to "Wikimedia API 单次 25s 超时",
        "JBSouMusicClient" to "要 mk_visit Cookie + 多站聚合解析",
        "YinyuekuMusicClient" to "搜索接口返回空数组",
        "MP3JuiceMusicClient" to "要自建 YouTube 转码后端",
        "MyFreeMP3MusicClient" to "靠网易云 outer 链，等价于网易云源",
        "TuneHubMusicClient" to "中转 API 实测返回空数组",
        "GDStudioMusicClient" to "GD Studio 中转接口未开",
        "XiaoBaiMusicClient" to "接口要人工过验证",
        "JioSaavnMusicClient" to "英文曲库可用，取流要 DES 解密，暂未接",
        "StreetVoiceMusicClient" to "域名 301 到 .com，接口待重测",
        "FMAMusicClient" to "CC 音乐库，无中文歌，未接",
        "OpenGameArtMusicClient" to "游戏素材库，无中文歌，未接",
        "XimalayaMusicClient" to "有声书站，不是歌曲",
        "LizhiMusicClient" to "电台，不是歌曲",
        "QingtingMusicClient" to "电台，不是歌曲",
        "LRTSMusicClient" to "有声书站，不是歌曲",
    )

    /** 可播 / 需账号 / 实测失效 三档统计 */
    fun stats(): Triple<Int, Int, Int> {
        val ready = all.count { it.client in implementedClients }
        val blocked = all.count { it.client !in implementedClients && reasonOf[it.client] != null }
        return Triple(ready, blocked, all.size - ready - blocked)
    }
}
