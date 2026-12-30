package com.yanchi.music

import android.app.Application
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.TokenStore
import com.yanchi.music.core.auth.UaPrefs
import com.yanchi.music.core.source.PrimarySource
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.SearchHistory
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.allowHardware
import coil3.SingletonImageLoader

class MusicApp : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        // 全局兜底要最早装：装晚了启动期的崩就捞不到
        com.yanchi.music.core.log.CrashGuard.install(this)
        com.yanchi.music.core.log.CrashGuard.reportLastCrash(this)
        CookieStore.init(this)
        SourceToggle.init(this)
        PrimarySource.init(this)
        TokenStore.init(this)
        UaPrefs.init(this)
        // 网络节奏（全局并发 + 同域间隔）：设置页可调，启动时先按上次的值推给两个闸
        com.yanchi.music.core.network.GatePrefs.init(this)
        Favorites.init(this)
        com.yanchi.music.data.local.PlaybackPrefs.init(this)
        com.yanchi.music.data.local.ThemePrefs.init(this)
        com.yanchi.music.data.local.VideoViewPrefs.init(this)
        com.yanchi.music.data.local.PipPrefs.init(this)
        com.yanchi.music.data.local.VideoPlayPrefs.init(this)
        SearchHistory.init(this)
        com.yanchi.music.data.local.LiveFollows.init(this)
        // 全部源只在这里装配一次；加源只改 data/source/SourceList
        // 传 this 是为了装载 assets/sources 与 filesDir/sources 下的声明式配置
        com.yanchi.music.data.source.SourceList.registerAll(this)
        // 夸克转存：目录记忆 + 启动清空上一次残留（没登录就直接跳过）
        com.yanchi.music.core.quark.QuarkStaging.init(this)
        com.yanchi.music.core.quark.QuarkStaging.clearOnLaunch()
        // 登录态保活：站点只在「有效期内收到请求」时才续期，所以每 3 小时打一遍。
        // 服务重启后闹钟会丢，这里每次启动都补排一次（已排过则不动，见 LoginKeepAlarm）
        com.yanchi.music.LoginKeepAlarm.schedule(this)
    }

    /**
     * 图片不允许走 hardware bitmap：软件渲染（包括 App 内 CPU 抓图、部分机型降级渲染）
     * 画硬件位图会直接抛 IllegalArgumentException，导致整块界面画不出来。
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context).allowHardware(false).build()
}
