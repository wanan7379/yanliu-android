package com.yanchi.music.core.source

/**
 * musicdl 2.14.2 的完整源清单（57 个），用来对照「还差哪些没接」。
 * 名字取自源码里的 MusicClientBuilder.REGISTERED_MODULES，中文名是站点本身的名字。
 */
object SourceCatalog {

    data class Entry(val client: String, val name: String, val group: String)

    val all: List<Entry> = listOf(
        // 独立平台 28
        Entry("NeteaseMusicClient", "网易云", "平台"),
        Entry("KuwoMusicClient", "酷我", "平台"),
        Entry("MiguMusicClient", "咪咕", "平台"),
        Entry("QQMusicClient", "QQ音乐", "平台"),
        Entry("KugouMusicClient", "酷狗", "平台"),
        Entry("BilibiliMusicClient", "B站", "平台"),
        Entry("SodaMusicClient", "汽水(抖音)", "平台"),
        Entry("AppleMusicClient", "Apple Music", "平台"),
        Entry("SpotifyMusicClient", "Spotify", "平台"),
        Entry("DeezerMusicClient", "Deezer", "平台"),
        Entry("TIDALMusicClient", "TIDAL", "平台"),
        Entry("QobuzMusicClient", "Qobuz", "平台"),
        Entry("SoundCloudMusicClient", "SoundCloud", "平台"),
        Entry("AudiusMusicClient", "Audius", "平台"),
        Entry("JooxMusicClient", "JOOX", "平台"),
        Entry("MOOVMusicClient", "MOOV", "平台"),
        Entry("YouTubeMusicClient", "YouTube", "平台"),
        Entry("StreetVoiceMusicClient", "StreetVoice", "平台"),
        Entry("FiveSingMusicClient", "5sing", "平台"),
        Entry("QianqianMusicClient", "千千音乐", "平台"),
        Entry("BodianMusicClient", "波点", "平台"),
        Entry("JamendoMusicClient", "Jamendo", "平台"),
        Entry("JioSaavnMusicClient", "JioSaavn", "平台"),
        Entry("SunoMusicClient", "Suno", "平台"),
        Entry("FMAMusicClient", "FMA", "平台"),
        Entry("CCMixterMusicClient", "ccMixter", "平台"),
        Entry("OpenGameArtMusicClient", "OpenGameArt", "平台"),
        Entry("WikimediaCommonsMusicClient", "Wikimedia", "平台"),
        // 第三方聚站 19
        Entry("MituMusicClient", "QQMP3", "聚合"),
        Entry("BuguyyMusicClient", "buguyy", "聚合"),
        Entry("GequbaoMusicClient", "歌曲宝", "聚合"),
        Entry("GequkeMusicClient", "歌曲客", "聚合"),
        Entry("GequhaiMusicClient", "歌曲海", "聚合"),
        Entry("YinyuedaoMusicClient", "音乐岛", "聚合"),
        Entry("FangpiMusicClient", "放屁网", "聚合"),
        Entry("XiagebaMusicClient", "下个吧", "聚合"),
        Entry("FiveSongMusicClient", "5song", "聚合"),
        Entry("KKWSMusicClient", "kkws", "聚合"),
        Entry("HeishanMusicClient", "黑山", "聚合"),
        Entry("HTQYYMusicClient", "好听音乐", "聚合"),
        Entry("TwoT58MusicClient", "2t58", "聚合"),
        Entry("YinyuekuMusicClient", "音乐库", "聚合"),
        Entry("MGMP3MusicClient", "MGMP3", "聚合"),
        Entry("LeedodoMusicClient", "乐多多", "聚合"),
        Entry("SgogoMusicClient", "sgogo", "聚合"),
        Entry("XMFWAVMusicClient", "xmfwav", "聚合"),
        Entry("JBSouMusicClient", "JBSou", "聚合"),
        // 音频/其他 10
        Entry("ITunesMusicClient", "iTunes", "其他"),
        Entry("XimalayaMusicClient", "喜马拉雅", "其他"),
        Entry("LizhiMusicClient", "荔枝", "其他"),
        Entry("QingtingMusicClient", "蜻蜓FM", "其他"),
        Entry("LRTSMusicClient", "懒人听书", "其他"),
        Entry("MP3JuiceMusicClient", "MP3Juice", "其他"),
        Entry("TuneHubMusicClient", "TuneHub", "其他"),
        Entry("GDStudioMusicClient", "GD Studio", "其他"),
        Entry("MyFreeMP3MusicClient", "MyFreeMP3", "其他"),
        Entry("XiaoBaiMusicClient", "小白音乐", "其他"),
    )

    /** 已在本 App 里实现、能直接搜能播的源（对应 REGISTERED_MODULES 里的类名） */
    val implementedClients: Set<String> = setOf(
        "NeteaseMusicClient", "KuwoMusicClient", "MiguMusicClient", "BilibiliMusicClient",
        "MituMusicClient", "BuguyyMusicClient", "AudiusMusicClient", "GequbaoMusicClient",
        "FangpiMusicClient", "YinyuedaoMusicClient",
    )
}
