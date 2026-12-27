package com.yanchi.music.core.bridge

import android.content.Context
import android.webkit.WebView
import com.yanchi.music.core.log.YLog

/**
 * 系统 WebView 内核信息。
 *
 * 为什么需要它：Android 上的 `android.webkit.WebView` 不是我们打包进来的，是系统里的一个
 * 独立 provider APK（Chrome / Android System WebView），Google 通过 Play 单独给它打补丁。
 * 这带来两个后果 ——
 *  1. 好处：包体零占用，内核跟着系统自动更新；
 *  2. 麻烦：**内核可能是旧的**，而抖音的 webmssdk（a_bogus 现签）对 Chromium 版本有要求，
 *     太旧的内核上它初始化就会失败，表现是「开页 20 秒什么也没截到」，用户只看到卡住。
 *
 * 所以这里把内核版本集中读一处：启动时进日志、设置页「关于」里给用户看、现签链路用它做门槛。
 */
object WebViewInfo {

    /**
     * 现签要求的最低 Chromium 主版本。
     *
     * 取 100 这条线的理由：抖音 webmssdk 在 Chromium 100（2022-03）之后才稳定使用
     * 现在这套 `byted_acrawler` 初始化路径，更老的版本上它连全局都不挂。
     * 这只用来「不硬跑」，不是精确判据 —— 100 以上也不保证能过，只是不必白等 30 秒。
     */
    const val MIN_MAJOR = 100

    data class Info(val pkg: String, val version: String, val major: Int)

    @Volatile
    private var cached: Info? = null

    /** 读当前 provider（`WebView.getCurrentWebViewPackage()`，API 26 起，正好是 minSdk）。 */
    fun current(ctx: Context): Info {
        cached?.let { return it }
        val info = runCatching {
            val pi = WebView.getCurrentWebViewPackage()
            if (pi != null) {
                Info(pi.packageName, pi.versionName ?: "?", majorOf(pi.versionName))
            } else {
                // 还没初始化过 WebView 时可能回 null，退回 UA 里那条 Chrome/x
                val ua = android.webkit.WebSettings.getDefaultUserAgent(ctx)
                val v = Regex("Chrome/([0-9.]+)").find(ua)?.groupValues?.get(1) ?: "?"
                Info("（未知 provider）", v, majorOf(v))
            }
        }.getOrElse { Info("（读不到）", "?", 0) }
        cached = info
        return info
    }

    /** 内核太旧（读不到版本时按「不旧」处理，别因为读不到就把功能关掉）。 */
    fun tooOld(ctx: Context): Boolean {
        val major = current(ctx).major
        return major in 1 until MIN_MAJOR
    }

    /** 一行给人看的：`com.google.android.webview 130.0.6723.58` */
    fun short(ctx: Context): String {
        val i = current(ctx)
        return "${i.pkg} ${i.version}"
    }

    /** 启动时打一条，出问题时一眼能看出是不是内核太旧。 */
    fun logOnce(ctx: Context) {
        val i = current(ctx)
        val tail = if (i.major in 1 until MIN_MAJOR) "（低于 $MIN_MAJOR，现签会跳过）" else ""
        YLog.i("web", "系统 WebView 内核 ${i.pkg} ${i.version}$tail")
    }

    private fun majorOf(v: String?): Int = v?.substringBefore('.')?.toIntOrNull() ?: 0
}
