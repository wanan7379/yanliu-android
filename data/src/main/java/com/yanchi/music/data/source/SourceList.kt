package com.yanchi.music.data.source

import android.content.Context
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.decl.DeclarativeLiveSource
import com.yanchi.music.data.source.decl.DeclarativeSource
import com.yanchi.music.data.source.decl.SourcePack

/**
 * 全部源在这里装配，顺序即优先级。
 *
 * 加一个源只做两件事：在 `data/source/<名字>/` 下写一个实现 [MusicSource] 的类并声明 `spec`，
 * 在 [builders] 里加一行。其余地方全部从注册表读（搜索聚合、内容源开关、登录项对照、封面补齐），
 * 不要再往 `MusicViewModel`、`SourcesScreen` 里加 id 或名字。
 */
object SourceList {

    private val builders: List<() -> MusicSource> = listOf(
        { com.yanchi.music.data.source.netease.NeteaseSource() },
        // 酷我 / 咪咕 / 喜马拉雅 / 荔枝 / QQMP3 / 各类夸克转存站都是声明式源，
        // 由 registerAll 第二段从 assets/sources/*.json 装配，所以这里只留手写的那几个。
        // 注：喜马拉雅付费集取不到流是有意的取舍（手写 xm-sign 只服务 180 秒试听，未迁）。
        { com.yanchi.music.data.source.bilibili.BilibiliSource() },
        // 抖音只出视频推荐流（不能搜歌），注册进来是为了「内容源」有它自己的开关
        { com.yanchi.music.data.source.douyin.DouyinSource() },
        // 懒人听书：搜索/章节走 HTTP，取流走隐藏 WebView 现签
        { com.yanchi.music.data.source.lrts.LrtsSource() },
    )

    fun registerAll(ctx: Context? = null) {
        builders.forEach { SourceRegistry.register(it()) }

        // 直播源单独注册：它们不是 MusicSource（不该进热歌池/音乐主力源候选）。
        // B 站与它的音乐/视频源同 id，开关复用同一个；虎牙、斗鱼是纯直播源，各有自己的开关。
        SourceRegistry.registerLive(com.yanchi.music.data.source.bilibili.BilibiliLiveSource())
        SourceRegistry.registerLive(com.yanchi.music.data.source.huya.HuyaLiveSource())
        SourceRegistry.registerLive(com.yanchi.music.data.source.douyu.DouyuLiveSource())
        // 抖音直播：和视频源共用 `soda` 开关。推荐流只出第 0 页（换一批语义），进房要登录 Cookie。
        SourceRegistry.registerLive(com.yanchi.music.data.source.douyin.DouyinLiveSource())

        // 表情包能力：界面按评论/弹幕自带的 platform 取，不再直连具体实现
        SourceRegistry.registerEmote(com.yanchi.music.data.social.EmotePacks)
        SourceRegistry.registerEmote(com.yanchi.music.data.social.DouyinEmotes)

        // 发现页书架：听书分类架、地区电台架。界面只问 ShelfHub，不认蜻蜓这个类
        com.yanchi.music.data.discover.ShelfHub.register(com.yanchi.music.data.source.qingting.QingtingShelf)

        // 声明式源：同一个 id 覆盖掉上面注册的内置实现。顺序是有意的——先内置、后覆盖，
        // 这样外置配置坏了时注册表里躺着的是内置那份，不会「源直接消失」。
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

            // 直播配置：同样「先手写、后配置」，同 id 时配置接管列表能力。
            // base 传的就是此刻注册表里那份手写实现 —— 取流/弹幕/关注/批量状态由它继续提供，
            // 否则「按 id 整份替换」会把配置管不着的能力一起顶掉。
            val liveCfgs = runCatching { SourcePack.loadLive(ctx) }
                .onFailure { YLog.w("registry", "直播配置装载失败，全部走内置：${it.message}") }
                .getOrDefault(emptyList())
            for (cfg in liveCfgs) {
                runCatching {
                    SourceRegistry.registerLive(
                        DeclarativeLiveSource(cfg, base = SourceRegistry.live(cfg.id)),
                    )
                }.onFailure {
                    YLog.w("registry", "直播配置 ${cfg.id} 装配失败，保留内置实现：${it.message}")
                }
            }

            // 直播脚本源：`assets/sources/js/live/<id>.js`。配置表达不了的那几家
            // （分区两级嵌套、id 换 shortName、字符串人气、跨 host 取数）走这里，
            // 同样把同 id 手写源当 base，取流/弹幕/关注/批量状态由它继续提供。
            val jsLive = runCatching { SourcePack.loadJsLive(ctx) { id -> SourceRegistry.live(id) } }
                .onFailure { YLog.w("registry", "直播脚本源装载失败，全部走内置：${it.message}") }
                .getOrDefault(emptyList())
            for (src in jsLive) {
                runCatching { SourceRegistry.registerLive(src) }
                    .onFailure {
                        YLog.w("registry", "直播脚本源 ${src.id} 装配失败，保留内置实现：${it.message}")
                    }
            }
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
