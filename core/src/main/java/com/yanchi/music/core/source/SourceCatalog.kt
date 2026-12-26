package com.yanchi.music.core.source

/**
 * musicdl 2.14.2 的完整源清单：`modules/` 下共 57 个源类（sources 28 + thirdpartysites 18
 * + audiobooks 5 + common 6），用来对照「还差哪些没接」。
 *
 * 注意别只数 sources/ 和 thirdpartysites/：common/ 里还有 6 个「聚合 API 中转站」
 * （煎饼搜 JBSou / GDStudio / TuneHub / 小白 / MyFreeMP3 / MP3Juice）。煎饼搜 0.18.32 就接了，
 * 当时以为它是「不在 musicdl 里的野生站」，其实 musicdl 也有，一直算在 common/ 那 6 个里。
 *
 * 0.18.39 补齐了原来漏列的 20 条：以前只列了 32 条，界面上的「全清单对照」里
 * 压根看不到这 20 个站，等于连「差在哪」都没机会知道。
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
        Entry("SodaMusicClient", "抖音", "平台", "https://www.douyin.com"),
        Entry("AudiusMusicClient", "Audius", "平台", "https://audius.co"),
        Entry("FiveSingMusicClient", "5sing", "平台", "https://5sing.kugou.com"),
        Entry("QianqianMusicClient", "千千音乐", "平台", "https://music.taihe.com"),
        Entry("BodianMusicClient", "波点", "平台", null),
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
        Entry("YinyuekuMusicClient", "音乐库", "聚合", null),
        Entry("LeedodoMusicClient", "乐多多", "聚合", null),
        Entry("XMFWAVMusicClient", "xmfwav", "聚合", null),
        Entry("JBSouMusicClient", "JBSou", "聚合", null),
        // 音频/其他 9
        Entry("ITunesMusicClient", "iTunes", "其他", "https://itunes.apple.com"),
        Entry("XimalayaMusicClient", "喜马拉雅", "其他", "https://www.ximalaya.com"),
        Entry("LizhiMusicClient", "荔枝", "其他", "https://www.lizhi.fm"),
        Entry("QingtingMusicClient", "蜻蜓FM", "其他", "https://www.qingting.fm"),
        Entry("LRTSMusicClient", "懒人听书", "其他", null),
        // 0.18.39 补齐：musicdl 里有、本机一直没列的 20 个
        Entry("AppleMusicClient", "Apple Music", "其他", "https://music.apple.com"),
        Entry("CCMixterMusicClient", "ccMixter", "其他", "https://ccmixter.org"),
        Entry("FMAMusicClient", "Free Music Archive", "其他", "https://freemusicarchive.org"),
        Entry("JamendoMusicClient", "Jamendo", "其他", "https://www.jamendo.com"),
        Entry("OpenGameArtMusicClient", "OpenGameArt", "其他", "https://opengameart.org"),
        Entry("WikimediaCommonsMusicClient", "维基共享资源", "其他", "https://commons.wikimedia.org"),
        Entry("StreetVoiceMusicClient", "街声", "其他", "https://www.streetvoice.cn"),
        Entry("DeezerMusicClient", "Deezer", "平台", "https://www.deezer.com"),
        Entry("SpotifyMusicClient", "Spotify", "平台", "https://open.spotify.com"),
        Entry("TIDALMusicClient", "TIDAL", "平台", "https://tidal.com"),
        Entry("QobuzMusicClient", "Qobuz", "平台", "https://www.qobuz.com"),
        Entry("SoundCloudMusicClient", "SoundCloud", "平台", "https://soundcloud.com"),
        Entry("JooxMusicClient", "JOOX", "平台", "https://www.joox.com"),
        Entry("MOOVMusicClient", "MOOV", "平台", "https://moov.hk"),
        Entry("SunoMusicClient", "Suno", "平台", "https://suno.com"),
        Entry("YouTubeMusicClient", "YouTube", "视频", "https://www.youtube.com"),
        Entry("JioSaavnMusicClient", "JioSaavn", "平台", "https://www.jiosaavn.com"),
        Entry("MGMP3MusicClient", "MGMP3", "聚合", null),
        Entry("SgogoMusicClient", "sgogo", "聚合", null),
        Entry("TwoT58MusicClient", "2t58", "聚合", null),
        // 再补 5 个：它们藏在 modules/common/ 下（不是 sources/ 也不是 thirdpartysites/），
        // 之前按目录数只数到 51，实际 57 个源类
        Entry("GDStudioMusicClient", "GDStudio", "聚合", "https://music.gdstudio.xyz"),
        Entry("TuneHubMusicClient", "TuneHub", "聚合", "https://tunehub.sayqz.com"),
        Entry("XiaoBaiMusicClient", "小白音乐", "聚合", "https://music.90svip.cn"),
        Entry("MyFreeMP3MusicClient", "MyFreeMP3", "聚合", "https://www.myfreemp3.com.cn"),
        Entry("MP3JuiceMusicClient", "MP3Juice", "聚合", "https://mp3juice.sc"),
    )

    // 「本机接了哪些源」不再手写在这里：每个源自己声明 spec.musicdlClient，
    // 由 data/source/SourceIndex 从注册表反查（加源不用回来改这张表）。

    /**
     * 没接入的源，每一个的拦路虎都是实测过的，不是猜的：
     * 0.13.26 移除了 5 个：MyFreeMP3（网易云 outer 链代理，接了等于多一个网易云马甲，无增量）、
     * MGMP3 / sgogo（Cloudflare 盾 / 空首页，连详情页都拿不到）、2t58（三个域名全 000，且要过人机验证）、
     * 小白音乐（接口要人工过验证）。
     * 取流要夸克网盘 Cookie / 要 OAuth 或付费 token / 官方 API 已停用 / 本机连不上。
     */
    val reasonOf: Map<String, String> = mapOf(
        // ── 实测能接、只是还缺一份配置（不是技术障碍）──
        "CCMixterMusicClient" to "0.18.53 已按你的要求移除：境外站（NL，ccmixter.org），配置与用例一并删掉，git 历史里可取回",
        "AudiusMusicClient" to "0.18.53 已按你的要求移除：境外站（US，api.audius.co 走 Cloudflare），配置与用例一并删掉，git 历史里可取回",
        "ITunesMusicClient" to "0.18.53 已按你的要求移除：Apple 境外服务，本来就只给 30 秒试听，配置与用例一并删掉，git 历史里可取回",
        "OpenGameArtMusicClient" to "可接：搜索页实测 200，页面里就有 .ogg/.mp3 直链；缺一份 dom 配置（CC0 游戏音乐）",
        "FMAMusicClient" to "半可接：搜索页实测 200（带 Cookiebot 同意脚本），曲目直链要再进详情页解；没验到底",
        "StreetVoiceMusicClient" to "半可接：搜索是 HTML，取流要走 /api/v5/song/{id} 再 POST /hls/file 拿 m3u8；两步 + HLS，播放端得吃 m3u8",
        "WikimediaCommonsMusicClient" to "接口公开（MediaWiki API），但本机连 commons.wikimedia.org 实测 503 上游超时；出口通了再谈",
        // ── 只能给试听：接了也是阉割品 ──
        "JioSaavnMusicClient" to "song.getDetails 实测 media_url 为 null，只给 96kbps 的 media_preview_url —— 和 iTunes 的 30 秒试听同类，接了也放不出好音质",
        "AppleMusicClient" to "amp-api 要 Apple Developer JWT 签发的 token，音频还是 FairPlay 加密的 skd:// 流，第三方解不开（LoginSpecs 里已记录过同一结论）",
        // ── 要账号/OAuth：登录态换不来直链，接了只会骗人 ──
        "DeezerMusicClient" to "源码要 arl（账号 Cookie）",
        "SpotifyMusicClient" to "源码要 OAuth token + signature，音频另有 Widevine DRM",
        "TIDALMusicClient" to "源码要 access_token + client_id/client_secret",
        "QobuzMusicClient" to "源码要 app_id + user_auth_token",
        "SoundCloudMusicClient" to "源码要 oauth 的 client_id，官方 web client_id 会轮换，写死就过期",
        "JooxMusicClient" to "源码要 arl（账号 Cookie）",
        "MOOVMusicClient" to "源码要 arl（账号 Cookie）",
        "SunoMusicClient" to "源码要账号 token（生成式音乐站，登录只给创作，不给现成曲库）",
        "YouTubeMusicClient" to "源码要 oauth token，播放还要 signature/po_token 现签 —— 与抖音现签同类但更重",
        "JamendoMusicClient" to "api.jamendo.com 实测回 Invalid Client Id：要免费注册拿 client_id 才能搜",
        // ── 0.13.26 实测连站都进不去 ──
        "MGMP3MusicClient" to "Cloudflare 盾 / 空首页，连详情页都拿不到（0.13.26 实测）",
        "SgogoMusicClient" to "空首页（0.13.26 实测）",
        "TwoT58MusicClient" to "三个域名全 000，且要过人机验证（0.13.26 实测）",
        // ── common/ 下这 5 个都是「聚合 API 中转站」，卡点各不相同 ──
        "GDStudioMusicClient" to "要 makesign（自带 md5 + 左旋的私有算法，还绑版本号 2026.06.16），不是通用 md5 签名；且本机出口连 music.gdstudio.xyz 实测 503",
        "TuneHubMusicClient" to "Meting 中转：搜索实测通（tencent/kugou/migu 各回 9–11KB 真数据），但 type=url 实测回 200 空 text/html —— 拿不到音频，接了就只是空壳",
        "MyFreeMP3MusicClient" to "曲库只有网易外链 music.163.com/song/media/outer/url，实测该 id 302 到 /404（外链对多数曲目已关）；未逐个验完",
        "MP3JuiceMusicClient" to "先扒 mp3juice.sc 页面里的 apiKey，再经 theta.thetacloud.org 取 YouTube 转码流：本质是 YouTube 下载器，多一层中转",
        "XiaoBaiMusicClient" to "还没实测（POST 表单 + 站内 API），本轮没排上；先如实标未验证",
        // 网盘分享站：搜索能出，取流要夸克网盘登录后的 Cookie
        // 签名 / 风控 / 必须登录
        // 0.14.10 删掉两条过期项：抖音（soda）与懒人听书（lrts）都已接进注册表，
        // 留在 reasonOf 会让「全清单对照」里已接入的源还显示「未接入 + 卡在哪」，
        // 与内容源里能搜到 10 本、能现签直链的事实互相打架。
    )

}
