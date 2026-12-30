package com.yanchi.music.data.source.douyu

import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.douyin.DySignPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import kotlin.coroutines.resume

/**
 * 斗鱼关注：查状态 / 关注列表 / 关注·取关。
 *
 * ## 接口（2026-12-30 实打，全部带念澄的登录态）
 * - 查状态：`GET /wgapi/livenc/liveweb/follow/query?rids=<rid,rid,...>` → `{"error":0,"data":{"171717":0}}`
 *   （`0` 未关注、`1` 已关注；**参数名是复数 `rids`**，`rid`/`room_ids` 都回「参数错误」）
 * - 关注列表：`GET /wgapi/livenc/liveweb/follow/list?page=1&pageSize=10`
 * - 关注：`POST /wgapi/livenc/liveweb/follow/add`，body `rid=<rid>&ctn=<acf_ccn>`
 * - 取关：`POST /wgapi/livenc/liveweb/follow/rm`，同上
 *
 * ## 为什么「查」走 OkHttp、「改」走页面
 * 查询是纯 GET，站点不校验签名，带上 WebView 里那份登录 cookie 就能用
 * （`171717` 实测回 `{"error":0,"data":{"171717":0}}`），起个 WebView 太重。
 *
 * 改关注要 `ctn`（就是 `acf_ccn`），而 `acf_ccn` **必须现种**：
 * 老的那条调 `rm` 会回「您还没关注此直播间」，`/wgapi/.../csrfApi/getCsrfCookie` 又只回
 * `{"error":0,"data":{}}` 不给值 —— 只有 `GET /curl/csrfApi/getCsrfCookie` 会让服务端
 * 通过 `Set-Cookie` 种一条新的。所以这条只能用页面自己的 `fetch`（cookie 自动进出）。
 *
 * ## 已验证到哪一步（说清楚，别当全通）
 * - `rm`：**真跑成功**（`{"error":0,"msg":"已成功取关！"}`，复检 `total=1→0`）
 * - `query`：**真跑成功**（单个与逗号批量都通）
 * - `add`：用 `rid=999999999`（不存在的房）打通到业务层 —— 回
 *   `{"error":100101,"msg":"添加关注失败，请稍候再试~"}`；而 `rid=abc` / 空回「参数错误」。
 *   说明 csrf 与参数形状都对，**唯独没对真实房间实跑过一次关注**（那会真给主播加一个粉丝）。
 */
internal object DouyuFollow {

    private const val HOST = "www.douyu.com"
    private const val BASE = "https://www.douyu.com"

    private const val UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun headers(ck: String) = mapOf(
        "User-Agent" to UA,
        "Referer" to "$BASE/",
        "Cookie" to ck,
        "Accept" to "application/json, text/plain, */*",
    )

    /** 批量查关注状态。拿不到登录态就回空 map（界面按「未知」处理，不假装未关注） */
    suspend fun query(rids: List<String>): Map<String, Boolean> {
        if (rids.isEmpty()) return emptyMap()
        val ck = HiddenShell.cookieOf(HOST)
        if (ck.isBlank()) {
            YLog.w("douyu", "关注状态：本地没有斗鱼登录态，跳过")
            return emptyMap()
        }
        val url = "$BASE/wgapi/livenc/liveweb/follow/query?rids=" + rids.joinToString(",")
        val body = runCatching { Http.call(url, headers(ck)) { it.body.string() } }.getOrElse {
            YLog.w("douyu", "关注状态查询失败：${it.message}")
            return emptyMap()
        }
        return parseFlags(body)
    }

    /** 关注列表。字段只有 `room_id`/`url`/`room_name`/`nickname`，没有封面与人气，界面按缺省画 */
    suspend fun list(page: Int = 1, size: Int = 20): List<LiveRoom> {
        val ck = HiddenShell.cookieOf(HOST)
        if (ck.isBlank()) {
            YLog.w("douyu", "关注列表：本地没有斗鱼登录态，跳过")
            return emptyList()
        }
        val url = "$BASE/wgapi/livenc/liveweb/follow/list?page=$page&pageSize=$size"
        val body = runCatching { Http.call(url, headers(ck)) { it.body.string() } }.getOrElse {
            YLog.w("douyu", "关注列表失败：${it.message}")
            return emptyList()
        }
        return parseList(body)
    }

    /**
     * 关注 / 取关。走一个隐藏 WebView 里的 `fetch`：`acf_ccn` 由页面自己现种。
     *
     * @return 成功与否。失败会把站方 `msg` 打进日志，界面上不吞掉。
     */
    suspend fun setFollow(rid: String, on: Boolean): Boolean {
        if (rid.isBlank()) return false
        return DySignPool.gate.withLock { doSet(rid, on) }
    }

    private suspend fun doSet(rid: String, on: Boolean): Boolean = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(25_000) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val web = HiddenShell.makeWeb(ctx, HiddenShell.UA_DESKTOP)
                var done = false
                var injected = false
                fun finish(ok: Boolean, why: String) {
                    if (done) return
                    done = true
                    YLog.i("douyu", "关注操作 rid=$rid on=$on -> $why")
                    if (cont.isActive) cont.resume(ok)
                    HiddenShell.cleanup(web)
                }
                web.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        val s = m.message() ?: return true
                        if (s.startsWith("DY|")) finish(s.contains("OK"), s.removePrefix("DY|"))
                        return true
                    }
                }
                web.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (injected) return
                        injected = true
                        HiddenShell.main.postDelayed({
                            if (done) return@postDelayed
                            view.evaluateJavascript(script(rid, on)) { r ->
                                YLog.i("douyu", "关注脚本注入：${(r ?: "").take(20)}")
                            }
                        }, 1200)
                    }
                }
                cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                // 房间页本身会种 acf_ccn（首页不保证），所以拿房间页当宿主
                HiddenShell.injectCookies(HOST)
                HiddenShell.attach(box, web)
                web.loadUrl("$BASE/$rid")
                HiddenShell.main.postDelayed({ finish(false, "超时：页面侧没回结果") }, 20_000)
            }
        } ?: false
    }

    /**
     * 页面侧：先让服务端种一条新的 `acf_ccn`，再发关注/取关。
     *
     * `acf_ccn` 会有两条（`path=/` 的 `www.douyu.com` 与 `.douyu.com`），第一条才是有效的；
     * `document.cookie` 读到的是合并后的串，按「先出现者优先」取，和浏览器一致。
     */
    private fun script(rid: String, on: Boolean): String {
        val act = if (on) "add" else "rm"
        return """
(function(){
  function ctn(){ var m=document.cookie.match(/acf_ccn=([^;]+)/); return m?m[1]:''; }
  function done(s){ console.log('DY|'+s); }
  fetch('/curl/csrfApi/getCsrfCookie',{credentials:'include'})
    .then(function(){ return fetch('/wgapi/livenc/liveweb/follow/$act',{
        method:'POST', credentials:'include',
        headers:{'Content-Type':'application/x-www-form-urlencoded'},
        body:'rid=$rid&ctn='+encodeURIComponent(ctn())
      }); })
    .then(function(r){ return r.text(); })
    .then(function(t){
      var e=''; try{ e=JSON.parse(t).error; }catch(x){}
      done((e===0?'OK ':'FAIL ')+String(t).slice(0,180));
    })
    .catch(function(e){ done('FAIL '+e); });
})()
        """.trimIndent()
    }

    // ---------------- 解析 ----------------

    /** `{"error":0,"data":{"171717":0}}` → `{171717=false}`。1 = 已关注 */
    internal fun parseFlags(body: String): Map<String, Boolean> = runCatching {
        val o = AppJson.parseToJsonElement(body).jsonObject
        val data = o["data"] as? JsonObject ?: return emptyMap()
        data.mapNotNull { (k, v) ->
            val n = (v as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return@mapNotNull null
            // 站方只回 0/1；以后若加别的枚举，这里不认，免得把「未知」画成「未关注」
            if (n != 0 && n != 1) return@mapNotNull null
            k to (n == 1)
        }.toMap()
    }.getOrElse {
        YLog.w("douyu", "关注状态解析失败：${body.take(80)}")
        emptyMap()
    }

    /**
     * 关注列表。真实回包（2026-12-30 实打，空列表时）：
     * `{"error":0,"data":{"allColumn":[],"list":[],"limit":0,"pageCount":0,"nowPage":1,"total":0,...}}`
     * —— 房间在 **`data.list`**，不是 `data` 本身。
     *
     * 单个元素的字段（取关那轮从同一个接口实抓到的那条）：
     * `{"room_id":9263298,"url":"/171717","room_name":"和平小店来啦！！","nickname":"若若跑的贼快"}`
     *
     * **`url` 才是对外房号**：主播改房号后 `room_id` 会变、`url` 跟着变，
     * 拿 `room_id` 去进房会进到错的房（踩过）。
     */
    internal fun parseList(body: String): List<LiveRoom> = runCatching {
        val o = AppJson.parseToJsonElement(body).jsonObject
        val data = o["data"] as? JsonObject ?: return emptyList()
        val arr = data["list"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        arr.mapNotNull { el ->
            val x = el.jsonObject
            val rid = (x["url"] as? JsonPrimitive)?.contentOrNull?.trimStart('/').orEmpty()
            if (rid.isBlank()) return@mapNotNull null
            LiveRoom(
                id = rid,
                title = (x["room_name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                anchor = (x["nickname"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                sourceId = "douyu",
            )
        }
    }.getOrElse {
        YLog.w("douyu", "关注列表解析失败：${body.take(80)}")
        emptyList()
    }
}
