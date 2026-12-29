package com.yanchi.music.data.source

import android.content.Context
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.decl.DeclarativeSource
import com.yanchi.music.data.source.decl.SourcePack

/**
 * 全部源在这里装配，顺序即优先级（网易云 > 酷我 > 咪咕 > QQMP3 …）。
 *
 * **加一个源只做两件事**：
 * 1) 在 `data/source/<名字>/` 下写一个实现 [MusicSource] 的类，声明 `spec`；
 * 2) 在下面 [builders] 里加一行 `{ XxxSource() }`，位置决定它的优先级。
 *
 * 其余地方全部从注册表读：搜索聚合、内容源开关、登录项对照、封面/时长补齐。
 * 不要再往 `MusicViewModel`、`SourcesScreen` 里加 id 或名字。
 */
object SourceList {

    private val builders: List<() -> MusicSource> = listOf(
        { com.yanchi.music.data.source.netease.NeteaseSource() },
        // 酷我已改走 assets/sources/kuwo.json（声明式），不再有手写实现。
        // 它由下面 registerAll 的第二段从配置装配，所以不在这里占位。
        // 咪咕（migu）已改走 assets/sources/migu.json（声明式），不再有手写实现。
        // 它的响应加密由配置里的 `decode: "migu"` 解，算法仍在 core/crypto/MiguCrypto。
        // 喜马拉雅（ximalaya）已改走 assets/sources/ximalaya.json（声明式）：
        // 搜索/专辑走 www 的 revision 接口，取流走 m 站 tracks/{id}.json（免费集免签名）。
        // 手写那份的 xm-sign（AES-CBC + CRC32 + base62 + 查表 XOR）只为付费集的 180 秒试听服务，
        // 迁成配置后付费集取不到流——这是有意的取舍，不是漏迁。
        // `urlPaths` 这个配置能力（play_path_64 → play_path_32 → play_path 取第一个非空）就是为它加的。
        // 荔枝FM（lizhi）已改走 assets/sources/lizhi.json（声明式）。
        // 它的主播卡/主播详情靠配置里的 `albums.RADIO`（多类型那层），不再是手写特权。
        // QQMP3（mitu）已改走 assets/sources/mitu.json（声明式），不再有手写实现。
        // buguyy 已改走 assets/sources/buguyy.json（声明式），不再有手写实现。
        // gequbao 已改走 assets/sources/gequbao.json（声明式），不再有手写实现。
        // fangpi 已改走 assets/sources/fangpi.json（声明式），不再有手写实现。
        // 音乐岛（yinyuedao）已改走 assets/sources/yinyuedao.json（声明式）。
        // 它已经变成夸克分享站：搜索只给详情页，直链靠 stream.flow 六步转存（要登录夸克）。
        { com.yanchi.music.data.source.bilibili.BilibiliSource() },
        // 0.14.10：抖音只出视频推荐流（不能搜歌），注册进来是为了「内容源」有它自己的开关
        { com.yanchi.music.data.source.douyin.DouyinSource() },
        // 小蜜蜂 / 好听音乐 已改走 assets/sources/*.json（正则、多段拼接、登录态字段都能表达）
        // 0.18.53：Audius / ccmixter / iTunes 三个境外源按用户要求整源移除，配置与用例都已删。
        // 开开无损（kkws）已改走 assets/sources/kkws.json（声明式）：搜索是 dom 列表，
        // 详情页 openModel 的五段参数直接正则取，/getdown 解密出夸克分享，之后走 stream.flow；
        // 「无损站却给 MP3」这件事靠 qualityFromUrl 按直链后缀如实报档。手写 KkwsSource（213 行）已删除。
        // 黑山（heishan）已改走 assets/sources/heishan.json（声明式）：搜索是 dom 列表，
        // 详情页正则抠夸克分享链接，之后六步转存靠 stream.flow；FLAC 通道没链接时
        // 自动退 MP3 靠 flow 步骤的 `alt`。手写 HeishanSource（95 行）已删除。
        // 5song 已改走 assets/sources/fivesong.json（声明式）：详情页只发会话 Cookie
        // （flow 整串步骤共用一条 SessionCookies 罐），下载接口的 t 通道靠 `altBodies` 逐个试。
        // 歌曲客 / 歌曲海已改走 assets/sources/gequke.json 与 gequhai.json（声明式）：
        // 详情页的 window.mp3_extra_url 是「#→H、%→S 换字 + base64」，靠字段级 `decode` +
        // `thenPattern` 解出裸 pwd_id。手写 GeQuSource / FivesongSource 三个类都已删除。
        // 下个吧（xiageba）已改走 assets/sources/xiageba.json（声明式）：搜索/详情都是纯 JSON，
        // 详情 downloads[] 里两条夸克分享（FLAC 在前），flow 第 1 步正则取第一条再转存。
        // 手写 XiagebaSource（117 行）已删除。
        // 0.13.0：三个原清单里「卡住」的源，按实测通的路径接回来
        // 音乐库（yinyueku）已改走 assets/sources/yinyueku.json（声明式 POST 表单），不再有手写实现。
        // QQ 音乐（qq）已改走 assets/sources/qq.json（声明式），不再有手写实现。
        // 它的 uin 来自本地登录 Cookie，靠配置里的 cookieVars 每次现读。
        // 0.13.26：两个原来判「不可达 / 要解析器」的站，按实际结构接回来
        // jbsou 已改走 assets/sources/jbsou.json（声明式），不再有手写实现。
        // 蜻蜓FM（qingting）已改走 assets/sources/qingting.json（声明式）：
        // 搜索 `all.data` 节目与频道混排靠 `filter` 只留 program_*；频道页一页 30 集，
        // 靠 `detail.pages: 3` 拉三页合并；频道名/封面在 `channels/<id>` 另一份响应里，
        // 靠 `detail.info` + `${info.*}` 变量引进来；节目直链是 `prepare` 拿到带签名的
        // redirect 地址再 `follow` 跳 302；直播频率 `live:<id>` 走 `stream.live` 模板。
        // 手写 QingtingSource（492 行）已删除，只剩发现页的分类/地区导航留在
        // QingtingDiscover（那部分是页面结构，不属于源能力）。
        // 0.13.33：懒人听书（搜索/章节走 HTTP，取流走隐藏 WebView 现签）
        { com.yanchi.music.data.source.lrts.LrtsSource() },
    )

    fun registerAll(ctx: Context? = null) {
        builders.forEach { SourceRegistry.register(it()) }

        // 直播源单独注册：它们不是 MusicSource（不该进热歌池/音乐主力源候选）。
        // B 站与它的音乐/视频源同 id，开关复用同一个；虎牙、斗鱼是纯直播源，各有自己的开关。
        SourceRegistry.registerLive(com.yanchi.music.data.source.bilibili.BilibiliLiveSource())
        SourceRegistry.registerLive(com.yanchi.music.data.source.huya.HuyaLiveSource())
        SourceRegistry.registerLive(com.yanchi.music.data.source.douyu.DouyuLiveSource())
        // 抖音直播：和视频源共用 `soda` 开关。推荐流只出第 0 页（换一批语义），
        // 进房要登录 Cookie、取流走 douyincdn 的 HLS 四档，见 DouyinLiveSource 的注释。
        SourceRegistry.registerLive(com.yanchi.music.data.source.douyin.DouyinLiveSource())

        // 表情包能力：界面按评论/弹幕自带的 platform 取，不再直连具体实现
        SourceRegistry.registerEmote(com.yanchi.music.data.social.EmotePacks)
        SourceRegistry.registerEmote(com.yanchi.music.data.social.DouyinEmotes)

        // 发现页书架：听书分类架、地区电台架。界面只问 ShelfHub，不认蜻蜓这个类
        com.yanchi.music.data.discover.ShelfHub.register(com.yanchi.music.data.source.qingting.QingtingShelf)

        // 声明式源：同一个 id 覆盖掉上面注册的内置实现。
        // 顺序是有意的——先内置、后覆盖。这样外置配置坏了/解析不了时，
        // 注册表里躺着的是内置那份，等于什么都没发生，绝不会出现「源直接消失」。
        if (ctx != null) {
            runCatching { SourcePack.ensureDir(ctx) }
                .onFailure { YLog.w("registry", "外置配置目录建不出来，只用内置配置：${it.message}") }
            val configs = runCatching { SourcePack.load(ctx) }
                .onFailure { YLog.w("registry", "声明式源装载失败，全部走内置：${it.message}") }
                .getOrDefault(emptyList())

            for (cfg in configs) {
                runCatching { SourceRegistry.register(DeclarativeSource(cfg)) }
                    .onFailure {
                        YLog.w("registry", "声明式源 ${cfg.id} 装配失败，保留内置实现：${it.message}")
                    }
            }

            // 把「哪些源现在是配置驱动的」写进日志：出问题第一眼看这行就知道该改 JSON 还是改 Kotlin
            val decl = SourceRegistry.all().filterIsInstance<DeclarativeSource>().map { it.id }
            YLog.i("registry", "声明式源生效 ${decl.size} 个：${if (decl.isEmpty()) "无" else decl.joinToString(",")}")
        }

        // 本地源只解析本地曲目，不参与在线搜索，也不出现在「内容源」里
        SourceRegistry.register(com.yanchi.music.data.source.local.LocalSource())

        // 脚本源（engine = js）：能力写在 assets/sources/js/<id>.js 里，在站点自己的页面里执行。
        // 装载失败只跳过那一个源，不影响上面的手写与声明式源。
        if (ctx != null) {
            val jsSources = runCatching {
                com.yanchi.music.data.source.decl.SourcePack.loadJs(ctx)
            }.onFailure {
                com.yanchi.music.core.log.YLog.w("sourcepack", "脚本源装载失败：${it.message}")
            }.getOrDefault(emptyList())
            jsSources.forEach { SourceRegistry.register(it) }
        }
    }
}
