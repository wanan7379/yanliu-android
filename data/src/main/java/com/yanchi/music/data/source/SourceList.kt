package com.yanchi.music.data.source

import android.content.Context
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.SourceCatalog
import com.yanchi.music.data.source.decl.DeclarativeSource
import com.yanchi.music.data.source.decl.SourcePack

/**
 * 全部源在这里装配，顺序即优先级（网易云 > 酷我 > 咪咕 > QQMP3 …）。
 *
 * **加一个源只做两件事**：
 * 1) 在 `data/source/<名字>/` 下写一个实现 [MusicSource] 的类，声明 `spec`；
 * 2) 在下面 [builders] 里加一行 `{ XxxSource() }`，位置决定它的优先级。
 *
 * 其余地方全部从注册表读：搜索聚合、内容源开关、未接入清单、登录项对照、封面/时长补齐。
 * 不要再往 `MusicViewModel`、`SourcesScreen`、`SourceCatalog` 里加 id 或名字。
 */
object SourceList {

    private val builders: List<() -> MusicSource> = listOf(
        { com.yanchi.music.data.source.netease.NeteaseSource() },
        { com.yanchi.music.data.source.kuwo.KuwoSource() },
        { com.yanchi.music.data.source.migu.MiguSource() },
        { com.yanchi.music.data.source.qianqian.QianqianSource() },
        { com.yanchi.music.data.source.bodian.BodianSource() },
        { com.yanchi.music.data.source.fivesing.FiveSingSource() },
        { com.yanchi.music.data.source.ximalaya.XimalayaSource() },
        { com.yanchi.music.data.source.lizhi.LizhiSource() },
        { com.yanchi.music.data.source.mitu.MituSource() },
        { com.yanchi.music.data.source.buguyy.BuguyySource() },
        { com.yanchi.music.data.source.gequbao.GequbaoSource() },
        { com.yanchi.music.data.source.fangpi.FangpiSource() },
        { com.yanchi.music.data.source.yinyuedao.YinyuedaoSource() },
        { com.yanchi.music.data.source.bilibili.BilibiliSource() },
        // 0.14.10：抖音只出视频推荐流（不能搜歌），注册进来是为了「内容源」有它自己的开关
        { com.yanchi.music.data.source.douyin.DouyinSource() },
        { com.yanchi.music.data.source.itunes.ITunesSource() },
        { com.yanchi.music.data.source.htqyy.HtqyySource() },
        { com.yanchi.music.data.source.leedodo.LeedodoSource() },
        { com.yanchi.music.data.source.kkws.KkwsSource() },
        { com.yanchi.music.data.source.heishan.HeishanSource() },
        { com.yanchi.music.data.source.fivesong.FivesongSource() },
        { com.yanchi.music.data.source.gequsic.GequkeSource() },
        { com.yanchi.music.data.source.gequsic.GequhaiSource() },
        { com.yanchi.music.data.source.xiageba.XiagebaSource() },
        // 0.13.0：三个原清单里「卡住」的源，按实测通的路径接回来
        { com.yanchi.music.data.source.kugou.KugouSource() },
        { com.yanchi.music.data.source.yinyueku.YinyuekuSource() },
        { com.yanchi.music.data.source.qq.QQSource() },
        // 0.13.26：两个原来判「不可达 / 要解析器」的站，按实际结构接回来
        { com.yanchi.music.data.source.xmfwav.XmfwavSource() },
        { com.yanchi.music.data.source.jbsou.JbsouSource() },
        // 0.13.27：蜻蜓 FM（免登录搜索 + 节目直链）
        { com.yanchi.music.data.source.qingting.QingtingSource() },
        // 0.13.33：懒人听书（搜索/章节走 HTTP，取流走隐藏 WebView 现签）
        { com.yanchi.music.data.source.lrts.LrtsSource() },
    )

    fun registerAll(ctx: Context? = null) {
        builders.forEach { SourceRegistry.register(it()) }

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
    }
}

/**
 * 把「musicdl 清单」和本机注册表对上。以前这份映射手写在 `SourceCatalog` 里，
 * 加源时忘了改就会显示「未接入」；现在一律从各源的 `spec.musicdlClient` 反查。
 */
object SourceIndex {

    fun registryIdOf(client: String): String? =
        SourceRegistry.all().firstOrNull { it.spec.musicdlClient == client }?.id

    fun isImplemented(client: String): Boolean = registryIdOf(client) != null

    /** 可播 / 需账号 / 实测失效 三档统计（口径与原来一致） */
    fun stats(): Triple<Int, Int, Int> {
        val ready = SourceCatalog.all.count { isImplemented(it.client) }
        val blocked = SourceCatalog.all.count { !isImplemented(it.client) && SourceCatalog.reasonOf[it.client] != null }
        return Triple(ready, blocked, SourceCatalog.all.size - ready - blocked)
    }
}
