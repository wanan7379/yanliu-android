package com.yanchi.music.data.source.douyin

import android.webkit.WebView
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.resume

/**
 * 抖音签名 SDK（`window.byted_acrawler`）的自检。
 *
 * **为什么要有这个**：现签失败时界面只能说「签名 URL 没截到」，这句话把四五种原因揉成一团 ——
 * 内核太旧、脚本被拦、首页 reload 没走完、cookie 被清、登录态失效、被风控。
 * 其中前四种是**能在页面里直接问出来的**，不该让用户猜，也不该让我下次再靠「是不是签名不够快」去瞎归因
 * （0.22.3 就误判过一次）。
 *
 * **0.22.12 修了一次指标错误**：原来只查 `typeof byted_acrawler.sign`，而抖音网页版**已经没有 `.sign` 了**。
 * 宿主机 Chromium 138（与 App 内系统 WebView 同引擎）2026-12-28 实测 `www.douyin.com` 首页 / `jingxuan` /
 * `discover` 三页，`Object.keys(window.byted_acrawler)` 稳定是这十个：
 *
 * ```
 * frontierSign, getReferer, init, isWebmssdk, report,
 * setConfig, setTTWebid, setTTWebidV2, setTTWid, setUserMode
 * ```
 *
 * 十项里**没有 `sign`**（`typeof .sign === "undefined"`）；真正的签名入口是 `frontierSign`，
 * 返回 `{"X-Bogus":"……"}`（16 字符）。真机报 `acrawler=object sign=undefined` 与宿主机完全一致，
 * → 不是环境坏了，是**自检在查一个早就被删掉的 API**。所以判定改成看 `frontierSign` 能不能真算出东西。
 *
 * 同时把边界说清楚：`frontierSign` 算的是 **X-Bogus（16 字符）**，不是 a_bogus（202~214 字符）。
 * a_bogus 在网页里没有任何公开 API：`window.bdms` 实测只有 `Object.prototype` 上的成员，
 * `sign` / `getABogus` / `aBogus` 全 `undefined`，算法在 JSVMP（`_$webrt_*`）字节码里不对外。
 * → App 的 a_bogus **只能靠页面自己发请求、再截 URL**（`DyPage.grab`），这条路线本来就是对的；
 * 自检只回答「SDK 装好了吗、JSVMP 能跑吗」，不假装能自己签名。
 *
 * 不做什么：不在 Kotlin 里复刻签名算法，也不因为自检失败就伪造一个「成功」；它只负责把话说清楚。
 */
internal object DySelfCheck {

    data class Result(
        val verdict: DySignVerdict,
        /** `typeof window.byted_acrawler` 原样值：`object` / `undefined` / `function` … */
        val acrawler: String,
        /** `typeof window.byted_acrawler.sign` —— 现在正常就是 `undefined`，留着只为看清「老 API 回来了没」 */
        val sign: String,
        /** `typeof window.byted_acrawler.frontierSign` —— 现在的签名入口 */
        val frontier: String,
        val hasSigCookie: Boolean,
        val hasNonceCookie: Boolean,
        /** 在哪个 URL 上查的（区分首页与视频页） */
        val href: String,
        /** `Object.keys(byted_acrawler)` 逗号连接。SDK 改版时这一行比任何判定都值钱 */
        val keys: String = "",
        /** `frontierSign` 实算一次拿到的签名字符串长度；-1 = 试了但没出东西，0 = 没试（没有入口） */
        val signLen: Int = 0,
        /** 页面里 `_$webrt_*`（JSVMP 解释器）的个数。为 0 说明字节码根本没跑起来 */
        val webrt: Int = 0,
        /** navigator.platform；与 UA 声明的系统是否一致，是抖音放不放行的判据 */
        val platform: String = "",
        /** navigator.userAgent 原样（用来和 UA 设置比对） */
        val uaNow: String = "",
        val dpr: String = "",
        val screen: String = "",
        val at: Long = System.currentTimeMillis(),
    ) {
        val ok: Boolean get() = verdict == DySignVerdict.Ready

        fun brief(): String = "verdict=$verdict acrawler=$acrawler sign=$sign frontier=$frontier " +
            "keys=${keys.split(',').count { it.isNotBlank() }} " +
            "trySign=${if (signLen > 0) "${signLen}字" else if (signLen < 0) "失败" else "未试"} " +
            "jsvmp=$webrt " +
            "sigCookie=${if (hasSigCookie) "有" else "无"} nonce=${if (hasNonceCookie) "有" else "无"} " +
            "env=${envVerdict(uaNow, platform)} platform=${platform.take(18)} screen=$screen dpr=$dpr"
    }

    /**
     * UA 声称的系统 vs `navigator.platform` 实际报的，是否自洽。
     *
     * 这是 2026-12-28 宿主机对照实测出来的判据：同一个视频 URL、同一套登录态 Cookie，
     * UA 写 Windows（机器实际是 Linux）时评论按钮 0 个、`comment/list` 请求 0 条、标题空；
     * UA 用真实的 Linux 时评论按钮 12 个、`comment/list` 正常发出、标题是真实视频名。
     * 所以「签名 SDK 正常」不等于「页面会被放行」—— 环境不自洽时页面只给一个首页壳。
     */
    internal fun envVerdict(ua: String, platform: String): String {
        if (ua.isBlank() || platform.isBlank()) return "未知"
        val win = ua.contains("Windows NT", true)
        val android = ua.contains("Android", true)
        val ios = ua.contains("iPhone", true) || ua.contains("iPad", true)
        val mac = ua.contains("Macintosh", true) || ua.contains("Mac OS X", true)
        val platLinux = platform.contains("Linux", true)
        val platWin = platform.contains("Win", true)
        val platMac = platform.contains("Mac", true)
        val platArm = platform.contains("arm", true) || platform.contains("aarch", true)
        return when {
            win && platWin -> "自洽"
            win -> "矛盾(UA说Windows，platform是$platform)"
            android && platLinux -> "自洽"
            android && platWin -> "矛盾(UA说Android，platform是$platform)"
            ios -> "疑似不一致(UA说iOS，platform是$platform)"
            mac && platMac -> "自洽"
            mac -> "矛盾(UA说Mac，platform是$platform)"
            platLinux && platArm -> "自洽($platform)"
            else -> "疑似不一致(platform=$platform)"
        }
    }

    @Volatile
    var last: Result? = null
        private set

    /**
     * 自检脚本。返回对象，WebView 会自动 JSON 化，比返回拼接字符串少一层转义坑。
     *
     * 三件事：
     * 1. 枚举 SDK 的成员名（站点改版后靠这行定位，不靠猜）；
     * 2. 数 `_$webrt_*` 有几个 —— 抖音把签名算法编译成 JSVMP 字节码，没有这个就等于没跑；
     * 3. 拿 `frontierSign` 实算一次（三种形参依次试，实测带 `X-MS-STUB` header 的那种能出 `X-Bogus`），
     *    出了就记长度，说明 SDK 真能干活，而不是只挂了个空壳。
     *
     * 只记长度，不把签名值送出来 —— 值对排查没意义，还会在日志里落一段可复用的令牌。
     */
    private const val JS = """(function(){
  var out = { ac: 'undefined', sign: 'undefined', frontier: 'undefined', init: 'undefined',
              keys: '', webrt: 0, xb: 0, href: '' };
  var a = window.byted_acrawler;
  try { out.ac = typeof a; } catch (e) { out.ac = 'throw'; }
  try { out.sign = typeof (a && a.sign); } catch (e) { out.sign = 'throw'; }
  try { out.frontier = typeof (a && a.frontierSign); } catch (e) { out.frontier = 'throw'; }
  try { out.init = typeof (a && a.init); } catch (e) {}
  try { out.keys = a ? Object.keys(a).join(',') : ''; } catch (e) {}
  try {
    var k = Object.keys(window), n = 0;
    for (var i = 0; i < k.length; i++) { if (k[i].indexOf('_${'$'}webrt') === 0) n++; }
    out.webrt = n;
  } catch (e) {}
  try {
    if (a && typeof a.frontierSign === 'function') {
      out.xb = -1;
      var tries = [
        function(){ return a.frontierSign('', ''); },
        function(){ return a.frontierSign({ url: location.href, headers: { 'X-MS-STUB': '' } }); },
        function(){ return a.frontierSign({ headers: { 'X-MS-STUB': '1' } }); }
      ];
      for (var j = 0; j < tries.length; j++) {
        try {
          var r = tries[j]();
          if (r && typeof r === 'object' && r['X-Bogus']) { out.xb = String(r['X-Bogus']).length; break; }
        } catch (e2) {}
      }
    }
  } catch (e) {}
  try { out.href = location.href || ''; } catch (e) {}
  try {
    out.plat = (navigator.platform || '');
    out.ua = (navigator.userAgent || '');
    out.dpr = String(window.devicePixelRatio || 0);
    out.screen = (window.screen ? (screen.width + 'x' + screen.height) : '');
  } catch (e) {}
  return out;
})()"""

    /**
     * 在给定页面上跑一次自检，结果写日志并缓存。
     *
     * 必须在**主线程**调用（`evaluateJavascript` 的硬要求），所以调用点都在 `onPageFinished` 里。
     * 任何异常都吞掉并返回 null —— 自检本身挂了不该影响签名流程。
     */
    suspend fun check(web: WebView, tag: String = ""): Result? {
        val raw = evaluate(web, JS) ?: run {
            YLog.w("douyin", "自检${tag}没拿到结果（evaluateJavascript 空回）")
            return null
        }
        val ac: String
        val sign: String
        val frontier: String
        val href: String
        val keys: String
        val xb: Int
        val webrt: Int
        val platform: String
        val uaNow: String
        val dpr: String
        val screen: String
        try {
            val o = com.yanchi.music.core.json.AppJson.parseToJsonElement(raw).jsonObject
            ac = o["ac"]?.jsonPrimitive?.contentOrNull.orEmpty()
            sign = o["sign"]?.jsonPrimitive?.contentOrNull.orEmpty()
            frontier = o["frontier"]?.jsonPrimitive?.contentOrNull.orEmpty()
            href = o["href"]?.jsonPrimitive?.contentOrNull.orEmpty()
            keys = o["keys"]?.jsonPrimitive?.contentOrNull.orEmpty()
            xb = o["xb"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            webrt = o["webrt"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            platform = o["plat"]?.jsonPrimitive?.contentOrNull.orEmpty()
            uaNow = o["ua"]?.jsonPrimitive?.contentOrNull.orEmpty()
            dpr = o["dpr"]?.jsonPrimitive?.contentOrNull.orEmpty()
            screen = o["screen"]?.jsonPrimitive?.contentOrNull.orEmpty()
        } catch (e: Throwable) {
            YLog.w("douyin", "自检${tag}结果解析失败：${raw.take(120)}")
            return null
        }

        // cookie 从 CookieManager 读而不是 document.cookie：后者读不到 HttpOnly，
        // 而这两条哪条被设成 HttpOnly 由站点决定，不该让客户端自己猜。
        val ck = runCatching { HiddenShell.cookieOf("www.douyin.com") }.getOrDefault("")
        val hasSig = ck.contains("__ac_signature=")
        val hasNonce = ck.contains("__ac_nonce=")

        val verdict = verdictOf(ac, sign, frontier, xb > 0, hasSig)
        val r = Result(
            verdict, ac, sign, frontier, hasSig, hasNonce, href, keys, xb, webrt,
            platform, uaNow, dpr, screen,
        )
        last = r
        val line = "自检${tag}：${r.brief()} @ ${href.take(60)}"
        if (r.ok) YLog.i("douyin", "$line → ${hint(r)}") else YLog.w("douyin", "$line → ${hint(r)}")
        return r
    }

    /** 一句话解释「这次为什么不行」，给日志和评论失败的提示共用 */
    fun hint(r: Result): String = when (r.verdict) {
        DySignVerdict.Ready -> "签名 SDK 正常（frontierSign 能算出 ${r.signLen} 字签名）"
        DySignVerdict.Unknown -> "还没跑过自检"
        DySignVerdict.NoSdk ->
            "抖音签名脚本没挂上（byted_acrawler 是 ${r.acrawler}）。常见原因：系统 WebView 内核太旧、" +
                "页面脚本被拦、或这一页还没加载完 —— 先看设置里「网页内核」那一行"
        DySignVerdict.NoApi ->
            "签名 SDK 只挂了一半：成员「${r.keys.ifBlank { "空" }}」，" +
                "frontierSign=${r.frontier}，实算${if (r.signLen < 0) "失败" else "没试"}，" +
                "页面里的 JSVMP 解释器 ${r.webrt} 个。" +
                "这不是抖音整体挂了 —— feed 走裸 POST，不经过这个 SDK；" +
                "重开一次 App 让它重新加载首页，多半就好"
        DySignVerdict.NoSignature ->
            "签名入口在也能算，但没算出 __ac_signature（首页那次自动刷新没走完，或 cookie 被清）。" +
                "重开一次 App 让它重新加载首页通常就好"
    }

    /**
     * 评论没读到时给用户看的话。
     *
     * 按自检结果分开说 —— 「SDK 没挂」和「挂了一半」的用户动作完全不同（一个去看内核、一个重开）。
     * 另外必须点明：**签名这条不通不等于抖音整体不通**，feed 是裸 POST，跟这个 SDK 无关；
     * 评论真正被挡的是登录身份（UIFID，0.22.3 宿主机实测 `aweme/detail` 回 403 Uifid Not Found）。
     * 不说清楚，用户看到「签名没过」就会以为整个抖音源都废了。
     */
    fun failText(): String {
        val r = last ?: return DEFAULT
        return when (r.verdict) {
            DySignVerdict.NoSdk, DySignVerdict.NoApi, DySignVerdict.NoSignature ->
                "$DEFAULT\n（自检：${hint(r)}；feed 不受影响，这一条只挡评论）"
            // Ready / Unknown：签名这条是通的，别把锅扣在签名上
            else -> DEFAULT
        }
    }

    private const val DEFAULT = "抖音评论没读到：签名 URL 没截到（WebView 没跑起来或风控）"

    /** `evaluateJavascript` 的 suspend 包装：回调在 UI 线程，结果可能带引号（字符串返回值） */
    private suspend fun evaluate(web: WebView, js: String): String? =
        suspendCancellableCoroutine { cont ->
            runCatching {
                web.evaluateJavascript(js) { v -> if (cont.isActive) cont.resume(v) }
            }.onFailure { if (cont.isActive) cont.resume(null) }
        }
}
