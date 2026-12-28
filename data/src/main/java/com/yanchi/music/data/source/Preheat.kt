package com.yanchi.music.data.source

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.douyin.DouyinSource
import com.yanchi.music.data.source.douyin.DyWarm

/**
 * App 启动后的「源预热」入口。
 *
 * 现在只有一件：把抖音的常驻签名页开起来（[DyWarm]）—— 它省的是每次现签
 * 「新建 WebView + 首次跑 webmssdk」的 3–8 秒固定成本。
 *
 * 放在这里而不是 UI 直接调抖音：界面不该知道有哪个源、更不该知道抖音有个常驻页。
 * 以后别的源要预热（比如懒人听书），在 [start] 里加一行，UI 一个字不改。
 */
object Preheat {

    suspend fun start() {
        // 关掉的源不预热。用户在「内容源」把抖音关了，还替它常驻一个 WebView
        // 就是白占内存 + 白跑一次 https（0.24.4 模拟器实测：开关关了照样起）。
        if (!SourceToggle.isEnabled(DouyinSource.ID)) {
            YLog.i("preheat", "抖音源已关，跳过预热")
            return
        }
        runCatching { DyWarm.prewarm() }
            .onFailure { YLog.w("preheat", "预热失败：${it.message}") }
    }
}
