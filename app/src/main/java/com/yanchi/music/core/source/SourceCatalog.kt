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
    )
}
