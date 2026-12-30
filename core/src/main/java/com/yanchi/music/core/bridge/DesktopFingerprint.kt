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

    /**
     * 覆盖脚本。幂等：同一页面重复注入直接返回 'on'，不重复定义 getter。
     *
     * 2026-12-30 真机日志暴露三处**自相矛盾**，页面上的 `rmc-nocaptcha`（抖音风控）
     * 读的就是这套值，矛盾设备会被判高风险 → 登录一律转二次验证（扫码/刷脸）：
     *
     * ```
     * platform=Win32 cores=8 screen=1920x1080 dpr=3.5 touch=5 uaData=Android
     * ```
     *
     * 1. `uaData=Android`：`platform` 的 getter 在 `NavigatorUAData.prototype` 上，
     *    以前往**实例**上 defineProperty，不抛异常但读出来还是原值 —— 自检因此是**假绿**
     *    （日志里 `uaData=Android` 与 `uaDataPlatform=ok` 同时出现，就是这个 bug）。
     *    现在改覆盖原型，并补 `brands`/`getHighEntropyValues`。
     * 2. `dpr=3.5`：1920x1080 的桌面不可能有 3.5 的像素比（那是手机屏）。改成 1。
     *    `devicePixelRatio` 只影响绘制密度，CSS 坐标（点击命中）不变。
     * 3. `touch=5`：Windows 桌面 Chrome 是 0。桌面 UA 报 5 个触点，是另一处明显矛盾。
     *
     * 自检同步改成**读回真实值逐项比对**（[PROBE]），不再「defineProperty 没抛就算 ok」。
     * 这是对照实验：改完再登一次，若页面还是拉扫码/刷脸，那说明不再是指纹矛盾，
     * 得往「账号/设备被抖音判定风险」方向查 —— 那时关掉「桌面指纹对齐」开关也是一条对照。
     */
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
            def(Navigator.prototype, 'maxTouchPoints', 0, 'touch');
            try {
              var ua = navigator.userAgentData;
              var U = ua ? Object.getPrototypeOf(ua) : null;
              if (U) {
                def(U, 'platform', 'Windows', 'uaDataPlatform');
                def(U, 'mobile', false, 'uaDataMobile');
                def(U, 'brands', [
                  { brand: 'Chromium', version: '134' },
                  { brand: 'Google Chrome', version: '134' },
                  { brand: 'Not?A_Brand', version: '24' }
                ], 'uaDataBrands');
                try {
                  var ghev = U.getHighEntropyValues;
                  U.getHighEntropyValues = function(hints){
                    return ghev.call(this, hints).then(function(r){
                      r.platform = 'Windows';
                      r.platformVersion = '10.0.0';
                      r.architecture = 'x86';
                      r.bitness = '64';
                      r.model = '';
                      r.uaFullVersion = '134.0.0.0';
                      r.fullVersionList = [
                        { brand: 'Chromium', version: '134.0.0.0' },
                        { brand: 'Google Chrome', version: '134.0.0.0' },
                        { brand: 'Not?A_Brand', version: '24.0.0.0' }
                      ];
                      return r;
                    });
                  };
                  out.push('uaDataHigh=ok');
                } catch (e) { out.push('uaDataHigh=ERR'); }
              } else { out.push('uaDataPlatform=NO-API'); }
            } catch (e) { out.push('uaDataPlatform=ERR'); }
            def(Screen.prototype, 'width', 1920, 'sw');
            def(Screen.prototype, 'availWidth', 1920, 'saw');
            def(Screen.prototype, 'height', 1080, 'sh');
            def(Screen.prototype, 'availHeight', 1040, 'sah');
            def(Screen.prototype, 'colorDepth', 24, 'depth');
            def(Screen.prototype, 'pixelDepth', 24, 'pdepth');
            try {
              Object.defineProperty(window, 'devicePixelRatio', {
                get: function(){ return 1; }, configurable: true
              });
              out.push('dpr=ok');
            } catch (e) { out.push('dpr=ERR'); }
            try { delete Object.getPrototypeOf(navigator).webdriver; out.push('webdriver=ok'); } catch (e) {}
          } catch (e) { out.push('ERR ' + e); }
          return out.join(' ');
        })()
    """.trimIndent()

    /**
     * 自检：**读回真实值并逐项比对期望**，不符的字段名直接列出来。
     *
     * 以前只看 `defineProperty` 抛没抛，于是 `uaData=Android` 还能带一个 `uaDataPlatform=ok`，
     * 等于自检在替页面说谎 —— 这种情况必须能从日志里一眼看出来。
     */
    val PROBE: String = """
        (function(){
          try {
            var s = window.screen || {};
            var ua = navigator.userAgentData || {};
            var v = {
              platform: String(navigator.platform),
              cores: Number(navigator.hardwareConcurrency),
              screen: s.width + 'x' + s.height,
              dpr: Number(window.devicePixelRatio || 1),
              touch: Number(navigator.maxTouchPoints || 0),
              uaData: String(ua.platform || '-'),
              aligned: window.__ytFpAligned ? 1 : 0
            };
            var bad = [];
            if (v.platform !== 'Win32') bad.push('platform');
            if (v.cores !== 8) bad.push('cores');
            if (v.screen !== '1920x1080') bad.push('screen');
            if (v.dpr !== 1) bad.push('dpr');
            if (v.touch !== 0) bad.push('touch');
            if (v.uaData !== 'Windows') bad.push('uaData');
            return 'platform=' + v.platform
              + ' cores=' + v.cores
              + ' screen=' + v.screen
              + ' dpr=' + v.dpr
              + ' touch=' + v.touch
              + ' uaData=' + v.uaData
              + ' uaTail=' + String(navigator.userAgent || '').slice(-42)
              + ' aligned=' + v.aligned
              + ' 不符=' + (bad.length ? bad.join(',') : '无');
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
