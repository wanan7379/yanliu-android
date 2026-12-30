package com.yanchi.music.core.bridge

import android.webkit.WebView
import com.yanchi.music.core.log.YLog

/**
 * 让 WebView 的自报指纹与「桌面 UA」自洽。
 *
 * UA 说 Windows，而 Android WebView 的 `navigator.platform` 永远报 `Linux aarch64`、
 * `screen` 报手机尺寸 —— 这种硬矛盾是推断的风控触发点（页面发出的请求仍被 403 时先查这里）。
 * 这里只把后几个字段改成与桌面 UA 一致。
 *
 * 页面布局看 `window.innerWidth/innerHeight` 而不看 `screen`，所以改 `screen` 不会重排。
 */
object DesktopFingerprint {

    /**
     * 覆盖脚本，幂等（重复注入直接返回 'on'）。三处易错：
     * 1. `userAgentData` 的 getter 在 `NavigatorUAData.prototype` 上，往实例上 defineProperty
     *    不抛异常也不生效，自检会假绿 —— 所以覆盖原型，并补 `brands`/`getHighEntropyValues`。
     * 2. `devicePixelRatio` 必须 1：1920x1080 桌面不可能有 3.5 的像素比。它只影响绘制密度，CSS 坐标不变。
     * 3. `maxTouchPoints` 取 0（Windows 桌面 Chrome 就是 0）。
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
     * 自检：读回真实值逐项比对期望，不符的字段名直接列出来。
     * 只看 `defineProperty` 抛没抛会让自检替页面说谎。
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
