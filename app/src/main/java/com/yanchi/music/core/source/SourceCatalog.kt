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
        // 网盘分享站：搜索能出，取流要夸克网盘登录后的 Cookie
        // 签名 / 风控 / 必须登录
        // 0.14.10 删掉两条过期项：抖音（soda）与懒人听书（lrts）都已接进注册表，
        // 留在 reasonOf 会让「全清单对照」里已接入的源还显示「未接入 + 卡在哪」，
        // 与内容源里能搜到 10 本、能现签直链的事实互相打架。
    )

}
