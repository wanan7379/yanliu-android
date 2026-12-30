package com.yanchi.music.core.webview

import android.content.Context

/**
 * 抖音现签脚本的存放处。
 *
 * 设置页里能直接改这份脚本、当场在隐藏 WebView 里跑一次；改完存这里，
 * 之后拉抖音 feed 用的就是这一份 —— 不用再为一句 JS 重新打包。
 */
object DouyinHook {

    private const val PREF = "yanting_hook"
    private const val KEY = "douyin_js"
    private const val KEY_MOBILE_UA = "mobile_ua"

    /** 出厂脚本：包一层页面自己的 fetch / XHR，只截 `tab/feed` 的响应体，签名还是页面自己算。 */
    val DEFAULT = """
        (function(){
          if (window.__yt_hooked) return 'already';
          window.__yt_hooked = 1;
          window.__yt_feeds = [];
          var FEED = function(u){
            var s = String(u || '');
            return s.indexOf('module/feed') >= 0 || s.indexOf('tab/feed') >= 0;
          };
          var push = function(t){ if (t && t.length > 800) window.__yt_feeds.push(t); };
          try {
            var of = window.fetch;
            window.fetch = function(){
              var self = this, args = arguments, p = of.apply(self, args);
              try {
                var u = (args[0] && args[0].url) || String(args[0] || '');
                if (FEED(u)) {
                  p.then(function(r){
                    if (!r || !r.clone) return;
                    r.clone().text().then(push).catch(function(){});
                  }).catch(function(){});
                }
              } catch (e) {}
              return p;
            };
          } catch (e) {}
          try {
            var ox = XMLHttpRequest.prototype.open, os = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function(m, u){ this.__yt_u = u; return ox.apply(this, arguments); };
            XMLHttpRequest.prototype.send = function(){
              var x = this;
              try {
                if (FEED(x.__yt_u)) {
                  x.addEventListener('load', function(){
                    try { if (x.responseText) push(x.responseText); } catch (e) {}
                  });
                }
              } catch (e) {}
              return os.apply(this, arguments);
            };
          } catch (e) {}
          return 'hooked';
        })()
    """.trimIndent()

    /**
     * 只截「搜索」响应的那一段，**独立于 feed 那份**：
     * 用户改过 feed 脚本也不会把搜索弄坏，反过来也一样。
     * 命中 `/aweme/v1/web/general/search`、`/aweme/v1/web/search/item`
     * 与 `/aweme/v1/web/live/search`，响应体存进 `window.__yt_search`。
     *
     * 直播搜索那条是 2026-12-30 补的：`live.douyin.com/category/4_101` 页里的
     * `GET /aweme/v1/web/live/search/` 实测 200 / 648,701 字节 / `status_code:0`，
     * 之前漏了它，抓搜索样本时直播那半永远抓不到。
     */
    val SEARCH = """
        (function(){
          if (window.__yt_search_hooked) return 'already';
          window.__yt_search_hooked = 1;
          window.__yt_search = [];
          var HIT = function(u){
            var s = String(u || '');
            return s.indexOf('/aweme/v1/web/general/search') >= 0
                || s.indexOf('/aweme/v1/web/search/item') >= 0
                || s.indexOf('/aweme/v1/web/live/search') >= 0;
          };
          var push = function(t){ if (t && t.length > 200) window.__yt_search.push(t); };
          try {
            var of = window.fetch;
            window.fetch = function(){
              var p = of.apply(this, arguments);
              try {
                var u = (arguments[0] && arguments[0].url) || String(arguments[0] || '');
                if (HIT(u)) {
                  p.then(function(r){ if (r && r.clone) r.clone().text().then(push).catch(function(){}); }).catch(function(){});
                }
              } catch (e) {}
              return p;
            };
          } catch (e) {}
          try {
            var ox = XMLHttpRequest.prototype.open, os = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function(m, u){ this.__yt_u = u; return ox.apply(this, arguments); };
            XMLHttpRequest.prototype.send = function(){
              var x = this;
              try {
                if (HIT(x.__yt_u)) {
                  x.addEventListener('load', function(){
                    try { if (x.responseText) push(x.responseText); } catch (e) {}
                  });
                }
              } catch (e) {}
              return os.apply(this, arguments);
            };
          } catch (e) {}
          return 'hooked';
        })()
    """.trimIndent()

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 当前该跑的脚本：用户改过就用改过的，没有就用出厂这份 */
    fun script(ctx: Context): String =
        sp(ctx).getString(KEY, null)?.takeIf { it.isNotBlank() } ?: DEFAULT

    fun isCustom(ctx: Context): Boolean =
        sp(ctx).getString(KEY, null)?.isNotBlank() == true

    fun save(ctx: Context, js: String) {
        if (js.isBlank()) return
        sp(ctx).edit().putString(KEY, js).apply()
    }

    fun reset(ctx: Context) {
        sp(ctx).edit().remove(KEY).apply()
    }

    /** 跑脚本时用手机 UA 打开：桌面 UA + Android WebView 指纹对不上，容易被拦去验证码 */
    fun mobileUa(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_MOBILE_UA, true)

    fun setMobileUa(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(KEY_MOBILE_UA, on).apply()
    }
}
