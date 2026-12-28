package com.yanchi.music.core.bridge

import android.webkit.WebView
import com.yanchi.music.core.log.YLog

/**
 * 让 WebView 的自报指纹与「桌面 UA」自洽。
 *
 * 为什么需要它：念澄 2026-12-28 在 App 登录页里手动发抖音评论，页面**自己**发出的
 * `comment/publish` 请求带着完整 `a_bogus` / `msToken` / `verifyFp`，仍被服务端 403。
 * 那条请求自报的参数里有一处硬矛盾：
 *
 * ```
 * browser_version=Chrome/134  os_name=Windows 10  platform=PC     ← UA 说是 Windows 桌面
 * browser_platform=Linux+aarch64                                  ← navigator.platform 说是安卓内核
 * screen_width=361  screen_height=801                             ← screen 说的是手机
 * ```
 *
 * 前三个字段从 UA 推导，后两个从 `navigator.platform` 和 `screen` 现场读。
 * Android WebView 无论把 UA 设成什么，`navigator.platform` 永远报 `Linux aarch64`（宿主机内核），
 * 于是「桌面 Chrome」和「Linux arm64 屏幕 361 宽」同时出现在一个请求里 —— 这是**推断**的
 * 风控触发点，不是已证结论。所以这里只做一件事：把后几个字段改成与桌面 UA 一致，
 * 让下一次真机发评论成为一次干净的对照实验。
 *
 * 刻意**不动** `maxTouchPoints` 和 `devicePixelRatio`：
 *  - `maxTouchPoints = 0` 会让页面认定「没有触摸屏」，抖音的手势/点击分支可能整段不走，
 *    用户连评论按钮都点不开，实验就做不成了；
 *  - `devicePixelRatio` 参与 CSS 像素换算，改了会把版式算歪。
 *
 * 页面布局主要看 `window.innerWidth/innerHeight`，不看 `screen`，所以改 `screen` 不会重排。
 */
object DesktopFingerprint {

    /** 覆盖脚本。幂等：同一页面重复注入直接返回 'on'，不重复定义 getter */
    val JS: String = """
        (function(){
          if (window.__ytFpAligned) return 'on';
          window.__ytFpAligned = 1;
          var out = [];
          function def(obj, key, val, label) {
            try {
              Object.defineProperty(obj, key, { get: function(){ return val; }, configurable: true });
              out.push(label + '=ok');
            } catch (e) { out.push(label + '=ERR'); }
          }
          try {
            def(Navigator.prototype, 'platform', 'Win32', 'platform');
            def(Navigator.prototype, 'hardwareConcurrency', 8, 'cores');
            def(Navigator.prototype, 'deviceMemory', 8, 'mem');
            try {
              if (navigator.userAgentData) {
                def(navigator.userAgentData, 'platform', 'Windows', 'uaDataPlatform');
              }
            } catch (e) {}
            def(Screen.prototype, 'width', 1920, 'sw');
            def(Screen.prototype, 'availWidth', 1920, 'saw');
            def(Screen.prototype, 'height', 1080, 'sh');
            def(Screen.prototype, 'availHeight', 1040, 'sah');
            def(Screen.prototype, 'colorDepth', 24, 'depth');
            def(Screen.prototype, 'pixelDepth', 24, 'pdepth');
            try { delete Object.getPrototypeOf(navigator).webdriver; out.push('webdriver=ok'); } catch (e) {}
          } catch (e) { out.push('ERR ' + e); }
          return out.join(' ');
        })()
    """.trimIndent()

    /** 自检：把页面此刻真报出来的值读回来看（判「注入有没有生效、403 还怨不怨指纹」用） */
    val PROBE: String = """
        (function(){
          try {
            var s = window.screen || {};
            return 'platform=' + navigator.platform
              + ' cores=' + navigator.hardwareConcurrency
              + ' screen=' + s.width + 'x' + s.height
              + ' dpr=' + (window.devicePixelRatio || 1)
              + ' touch=' + (navigator.maxTouchPoints || 0)
              + ' uaData=' + ((navigator.userAgentData && navigator.userAgentData.platform) || '-')
              + ' uaTail=' + String(navigator.userAgent || '').slice(-42)
              + ' aligned=' + (window.__ytFpAligned ? 1 : 0);
          } catch (e) { return 'ERR ' + e; }
        })()
    """.trimIndent()

    /** 注入并记一条日志（结果里带每个字段是 ok 还是 ERR，失败不静默） */
    fun inject(web: WebView?, tag: String = "fp") {
        web ?: return
        runCatching {
            web.evaluateJavascript(JS) { r ->
                val msg = r?.removeSurrounding("\"") ?: "?"
                YLog.i(tag, "桌面指纹对齐：$msg")
            }
        }.onFailure { YLog.w(tag, "桌面指纹对齐注入失败：${it.message}") }
    }

    /** 读回当前指纹（只打日志，不改任何东西） */
    fun probe(web: WebView?, tag: String = "fp", why: String = "") {
        web ?: return
        runCatching {
            web.evaluateJavascript(PROBE) { r ->
                val msg = r?.removeSurrounding("\"") ?: "?"
                YLog.i(tag, "指纹自检${if (why.isBlank()) "" else "（$why）"}：$msg")
            }
        }.onFailure { YLog.w(tag, "指纹自检失败：${it.message}") }
    }
}
