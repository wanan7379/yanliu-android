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
        Entry("TuneHubMusicClient", "TuneHub", "其他", null),
        Entry("MyFreeMP3MusicClient", "MyFreeMP3", "其他", null),
        Entry("XiaoBaiMusicClient", "小白音乐", "其他", null),
    )

    /** 已在本 App 里实现、能直接搜能播的源（对应 REGISTERED_MODULES 里的类名） */
    val implementedClients: Set<String> = setOf(
        "NeteaseMusicClient", "KuwoMusicClient", "MiguMusicClient", "BilibiliMusicClient",
        "MituMusicClient", "BuguyyMusicClient", "AudiusMusicClient", "GequbaoMusicClient",
        "FangpiMusicClient", "YinyuedaoMusicClient", "ITunesMusicClient",
        "HTQYYMusicClient", "LeedodoMusicClient",
        "BodianMusicClient", "FiveSingMusicClient", "QianqianMusicClient", "XimalayaMusicClient",
        // 夸克网盘系（0.10.0）：搜索只是列表，点播才转存进「砚听音乐」目录
        "KKWSMusicClient", "HeishanMusicClient", "FiveSongMusicClient",
        "GequkeMusicClient", "GequhaiMusicClient", "XiagebaMusicClient",
        // 电台（0.10.0）：荔枝 FM 免登录可用，单独归到「电台」分类
        "LizhiMusicClient",
        // 0.13.0：原清单里判定「卡住」的三个源，换实测能通的路径接回来
        "KugouMusicClient", "YinyuekuMusicClient", "QQMusicClient",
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
        "BodianMusicClient" to "bodian",
        "FiveSingMusicClient" to "fivesing",
        "QianqianMusicClient" to "qianqian",
        "XimalayaMusicClient" to "ximalaya",
        "KKWSMusicClient" to "kkws",
        "HeishanMusicClient" to "heishan",
        "FiveSongMusicClient" to "fivesong_quark",
        "GequkeMusicClient" to "gequke",
        "GequhaiMusicClient" to "gequhai",
        "XiagebaMusicClient" to "xiageba",
        "LizhiMusicClient" to "lizhi",
        "KugouMusicClient" to "kugou",
        "YinyuekuMusicClient" to "yinyueku",
        "QQMusicClient" to "qq",
    )

    /**
     * 没接入的 44 个源，每一个的拦路虎都是实测过的，不是猜的：
     * 取流要夸克网盘 Cookie / 要 OAuth 或付费 token / 官方 API 已停用 / 本机连不上。
     */
    val reasonOf: Map<String, String> = mapOf(
        // 网盘分享站：搜索能出，取流要夸克网盘登录后的 Cookie
        "MGMP3MusicClient" to "本机域名级不可达(000)，未写解析器",
        "SgogoMusicClient" to "本机域名级不可达(000)，未写解析器",
        // 签名 / 风控 / 必须登录
        "SodaMusicClient" to "汽水接口要签名，抖音系登录必弹验证码",
        "TwoT58MusicClient" to "本机 2t58 三个域名全 000（DNS 层不通），且要过人机验证",
        "XMFWAVMusicClient" to "xmfwav 本机域名级不可达(000)",
        "JBSouMusicClient" to "要 mk_visit Cookie + 多站聚合解析",
        "MyFreeMP3MusicClient" to "靠网易云 outer 链，等价于网易云源",
        "TuneHubMusicClient" to "中转 API 实测返回空数组",
        "XiaoBaiMusicClient" to "接口要人工过验证",
        "QingtingMusicClient" to "电台；接口要 qingting_id + access_token，未登录用不了",
        "LRTSMusicClient" to "有声书；搜索接口实测返回 485「需要登录」",
    )

    /** 可播 / 需账号 / 实测失效 三档统计 */
    fun stats(): Triple<Int, Int, Int> {
        val ready = all.count { it.client in implementedClients }
        val blocked = all.count { it.client !in implementedClients && reasonOf[it.client] != null }
        return Triple(ready, blocked, all.size - ready - blocked)
    }
}
