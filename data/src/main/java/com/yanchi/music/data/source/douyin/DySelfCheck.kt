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
 * **探针是哪来的（不是我编的）**：`curl https://www.douyin.com/` 拿到的首页内联脚本里，
 * 原样写着这几行（2026-12-28 实测原文）：
 *
 * ```js
 * window.byted_acrawler.init({aid:99999999, dfp:0});
 * var __ac_nonce     = _f2("__ac_nonce"),
 *     __ac_signature = window.byted_acrawler.sign("", __ac_nonce);
 * _f3("__ac_signature", __ac_signature);
 * ...
 * window.location.reload();   // 签完把 cookie 写上，再刷一次首页
 * ```
 *
 * 所以自检只问四件事，每件都在这段脚本里有出处：
 * 1. `typeof window.byted_acrawler` —— SDK 这个对象挂上没；
 * 2. `typeof window.byted_acrawler.sign` —— 它是函数不是空壳（脚本加载了但没初始化完会是这样）；
 * 3. cookie 里有没有 `__ac_signature` —— SDK **真算过一次**并写回来了；
 * 4. cookie 里有没有 `__ac_nonce` —— 页面起手那次随机数也在，说明这段引导脚本跑过。
 *
 * 四条齐了才叫 Ready。只 1、2 齐、3 不齐，就是「SDK 在但没算成」，和「SDK 根本没在」是两种病，
 * 提示语必须分开 —— 前者重开 App 多半能好，后者要去看内核。
 *
 * 不做什么：不调用 `sign()` 自己造签名（那等于在 Kotlin 里复刻，早就不干了），
 * 也不因为自检失败就伪造一个「成功」；它只负责把话说清楚。
 */
internal object DySelfCheck {

    data class Result(
        val verdict: DySignVerdict,
        /** `typeof window.byted_acrawler` 原样值：`object` / `undefined` / `function` … */
        val acrawler: String,
        /** `typeof window.byted_acrawler.sign` */
        val sign: String,
        val hasSigCookie: Boolean,
        val hasNonceCookie: Boolean,
        /** 在哪个 URL 上查的（区分首页与视频页） */
        val href: String,
        val at: Long = System.currentTimeMillis(),
    ) {
        val ok: Boolean get() = verdict == DySignVerdict.Ready

        fun brief(): String = "verdict=$verdict acrawler=$acrawler sign=$sign " +
            "sigCookie=${if (hasSigCookie) "有" else "无"} nonce=${if (hasNonceCookie) "有" else "无"}"
    }

    @Volatile
    var last: Result? = null
        private set

    /** 自检脚本。返回对象，WebView 会自动 JSON 化，比返回拼接字符串少一层转义坑 */
    private const val JS = """(function(){
  var out = { ac: 'undefined', sign: 'undefined', href: '' };
  try { out.ac = typeof window.byted_acrawler; } catch (e) { out.ac = 'throw'; }
  try { out.sign = typeof (window.byted_acrawler && window.byted_acrawler.sign); } catch (e) { out.sign = 'throw'; }
  try { out.href = location.href || ''; } catch (e) {}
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
        val href: String
        try {
            val o = com.yanchi.music.core.json.AppJson.parseToJsonElement(raw).jsonObject
            ac = o["ac"]?.jsonPrimitive?.contentOrNull.orEmpty()
            sign = o["sign"]?.jsonPrimitive?.contentOrNull.orEmpty()
            href = o["href"]?.jsonPrimitive?.contentOrNull.orEmpty()
        } catch (e: Throwable) {
            YLog.w("douyin", "自检${tag}结果解析失败：${raw.take(120)}")
            return null
        }

        // cookie 从 CookieManager 读而不是 document.cookie：后者读不到 HttpOnly，
        // 而这两条哪条被设成 HttpOnly 由站点决定，不该让客户端自己猜。
        val ck = runCatching { HiddenShell.cookieOf("www.douyin.com") }.getOrDefault("")
        val hasSig = ck.contains("__ac_signature=")
        val hasNonce = ck.contains("__ac_nonce=")

        val verdict = verdictOf(ac, sign, hasSig)
        val r = Result(verdict, ac, sign, hasSig, hasNonce, href)
        last = r
        if (r.ok) {
            YLog.i("douyin", "自检${tag}通过：${r.brief()} @ ${href.take(60)}")
        } else {
            YLog.w("douyin", "自检${tag}没过：${r.brief()} @ ${href.take(60)} → ${hint(r)}")
        }
        return r
    }

    /** 一句话解释「这次为什么不行」，给日志和评论失败的提示共用 */
    fun hint(r: Result): String = when (r.verdict) {
        DySignVerdict.Ready -> "签名 SDK 正常"
        DySignVerdict.Unknown -> "还没跑过自检"
        DySignVerdict.NoSdk ->
            "抖音签名脚本没挂上（byted_acrawler 是 ${r.acrawler}）。常见原因：系统 WebView 内核太旧、" +
                "页面脚本被拦、或这一页还没加载完 —— 先看设置里「网页内核」那一行"
        DySignVerdict.NoSignature ->
            "签名脚本在，但没算出 __ac_signature（首页那次自动刷新没走完，或 cookie 被清）。" +
                "重开一次 App 让它重新加载首页通常就好"
    }

    /**
     * 评论没读到时给用户看的话。
     *
     * 以前是一句常量「签名 URL 没截到（WebView 没跑起来或风控）」—— 现在按自检结果分开说，
     * 因为「SDK 没挂」和「SDK 在但签名没过」这两个的用户动作完全不同（一个去看内核、一个重开）。
     * 没查过（Unknown）时退回原句，不假装知道原因。
     */
    fun failText(): String {
        val r = last ?: return DEFAULT
        return when (r.verdict) {
            DySignVerdict.NoSdk -> "$DEFAULT\n（自检：${hint(r)}）"
            DySignVerdict.NoSignature -> "$DEFAULT\n（自检：${hint(r)}）"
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
