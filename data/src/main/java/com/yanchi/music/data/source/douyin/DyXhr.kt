package com.yanchi.music.data.source.douyin

import android.graphics.Bitmap
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.yanchi.music.core.bridge.HiddenShell
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 抖音「借页面签名」的通用 HTTP 通道。
 *
 * 2026-12-30 宿主实证（chromium + 真 cookie，非推测）：
 * `live.douyin.com` / `www.douyin.com` 页面里自己的 `XMLHttpRequest` 会被 `sdk-glue`
 * 包一层，**自动补 `a_bogus` + `msToken`**；同一条 URL 在页面外裸放就是
 * `verify_check`（`/aweme/v1/web/live/search/` 543 字节空壳）或 `403 blocked`。
 *
 * 所以抖音的搜索 / 关注 / 发弹幕**不做纯算签名**，统一走「开一个真页面，让页面替我们发」。
 * （纯算 a_bogus 是 bdms 1.0.1.19 的 76-opcode JSVMP + SM3 + 魔改 RC4，
 * 文章只给骨架、salt 与 s3/s4 表在 VM 常量池里拿不到，且每次改版都要维护——
 * 这条路在能借页面时没有价值。）
 *
 * **抽取在页面里做**：搜索响应实测 648KB（直播）/ 960KB（视频），
 * 走 console 分片要两千多片，传输失败率比业务本身还高。JS 侧只回精简后的结果。
 */
internal object DyXhr {

    /** 与 [DySearch] / [DyFeed] 共用同一把闸：谁都独占那个隐藏 WebView */
    private const val PIECE = 1200

    /**
     * 页面侧按哪种条目抽。回包结构不一样，抽取器也不一样：
     * [SEARCH] 抽 `data[] / aweme_list[]` 里直播间的 `lives`，[VIDEO] 抽短视频，
     * [PARTITION] 抽分区翻页的 `data.room[]`。
     */
    enum class Mode(val code: Int) {
        SEARCH(0),
        VIDEO(1),
        PARTITION(2),
    }

    /**
     * 在 [pageUrl] 里用页面自己的 XHR 发 [reqUrl]，拿精简后的响应。
     *
     * @param pageUrl 撑签名的页面。`live.douyin.com/category/4_101` 与 `www.douyin.com/jingxuan`
     *   是不撞验证码的两个入口（`/search/` 下的任何路径一律验证码，实测 8542 字节中间页）。
     * @param host 注入 cookie 的域，要和 pageUrl 同站。
     * @param method GET / POST；POST 按 form 编码。
     * @param waitMs 整体预算。页面要等 secsdk 起来才包 XHR，注入后至少 2.5s 再发。
     * @param mode 抽哪种条目，见 [Mode]。
     * @return 页面侧抽取器吐出的 JSON 数组字符串；失败 null。
     */
    suspend fun fetch(
        pageUrl: String,
        reqUrl: String,
        method: String = "GET",
        body: String? = null,
        host: String = "live.douyin.com",
        waitMs: Long = 30_000,
        mode: Mode = Mode.SEARCH,
    ): String? = DySignPool.gate.withLock { inner(pageUrl, reqUrl, method, body, host, waitMs, mode) }

    private suspend fun inner(
        pageUrl: String,
        reqUrl: String,
        method: String,
        body: String?,
        host: String,
        waitMs: Long,
        mode: Mode,
    ): String? = withContext(Dispatchers.Main) {
        val box = HiddenShell.host()
        val ctx = box.context.applicationContext
        withTimeoutOrNull(waitMs + 15_000) {
            suspendCancellableCoroutine<String?> { cont ->
                val web = HiddenShell.makeWeb(ctx, HiddenShell.UA_DESKTOP)
                CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
                var done = false
                var injected = false
                val parts = LinkedHashMap<Int, String>()
                var want = 0
                val t0 = System.currentTimeMillis()
                fun finish(v: String?, why: String) {
                    if (done) return
                    done = true
                    YLog.i(
                        "douyin",
                        "XHR $method ${reqUrl.substringBefore('?').takeLast(40)} 结束（$why）：" +
                            "${v?.length ?: 0} 字节，耗时 ${System.currentTimeMillis() - t0}ms",
                    )
                    if (cont.isActive) cont.resume(v)
                    HiddenShell.cleanup(web)
                }
                web.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        val s = m.message() ?: return true
                        if (!s.startsWith("DX|")) return true
                        val seg = s.split('|', limit = 4)
                        if (seg.size == 4) {
                            val k = seg[1].toIntOrNull() ?: return true
                            want = seg[2].toIntOrNull() ?: want
                            parts[k] = seg[3]
                            if (want > 0 && parts.size >= want) {
                                val all = (1..want).mapNotNull { parts[it] }.joinToString("")
                                finish(all, "拿到响应体")
                            }
                        }
                        return true
                    }
                }
                web.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(view: WebView, d: RenderProcessGoneDetail): Boolean {
                        finish(null, "renderer 崩了")
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        if (injected) return
                        injected = true
                        YLog.i("douyin", "XHR 宿主页就绪：${url.take(60)}")
                        // secsdk 是异步起来的，太早发请求不会被签名 → 等 2.5s 再注入
                        HiddenShell.main.postDelayed({
                            if (done) return@postDelayed
                            val script = buildScript(reqUrl, method, body, mode)
                            view.evaluateJavascript(script) { r ->
                                YLog.i("douyin", "XHR 注入 -> ${(r ?: "").take(30)}")
                            }
                        }, 2500)
                    }

                    override fun onReceivedError(view: WebView, code: Int, desc: String, failingUrl: String) {
                        YLog.w("douyin", "XHR 宿主页失败 $code $desc")
                    }
                }
                cont.invokeOnCancellation { HiddenShell.cleanup(web) }
                HiddenShell.injectCookies(host)
                HiddenShell.attach(box, web)
                web.loadUrl(pageUrl)

                // 兜底：页面没成 / 请求卡住
                HiddenShell.main.postDelayed({
                    finish(null, "超时：页面侧没回响应")
                }, waitMs)
            }
        }
    }

    /**
     * 页面侧脚本：先装抽取器，再发 XHR，响应回来分片 console。
     *
     * 抽取器只取 [LiveRoom] 画得出来的字段；抖音搜索的条目 `lives` / `aweme_info` 都兼容，
     * 分区翻页的 `data.room[]` 由 `__dxExtractPartition` 单独抽。一个字段拿不到就留空，不猜。
     */
    private fun buildScript(reqUrl: String, method: String, body: String?, mode: Mode): String {
        val b = body ?: ""
        val modeCode = mode.code
    return """
(function(){
  var mode=${modeCode};
  var q=function(o,p,d){try{var a=p.split('.'),v=o;for(var i=0;i<a.length;i++){v=v[a[i]];if(v==null)return d}return v}catch(e){return d}};
  var arr0=function(v){return (v&&v.url_list&&v.url_list[0])||'';};
  window.__dxExtract=function(j){
    var arr=(j&&(j.data||j.aweme_list))||[];
    var out=[];
    for(var i=0;i<arr.length;i++){
      var it=arr[i]||{};
      var L=it.lives||it.aweme_info||it;
      var a=L.author||it.author||{};
      var online=Number(q(L,'stats.total_user',0)||q(L,'room_view_stats.display_value',0)||0)||0;
      out.push({
        id:String(L.aweme_id||L.id_str||it.aweme_id||''),
        uid:String(a.uid||q(a,'id_str','')||''),
        title:String(L.title||L.desc||it.desc||''),
        anchor:String(a.nickname||''),
        avatar:arr0(a.avatar_thumb)||arr0(a.avatar_larger),
        cover:arr0(L.cover)||arr0(q(L,'room.cover',null)),
        online:online,
        area:String(it.cate_name||q(L,'cate_name','')||'')
      });
    }
    return JSON.stringify(out);
  };
  // 分区翻页：`data.room[]`，条目可能直接是 room，也可能套一层 {room:{…}}，两种都认
  window.__dxExtractPartition=function(j){
    var d=(j&&j.data)||{};
    var arr=d.room||d.rooms||[];
    var out=[];
    for(var i=0;i<arr.length;i++){
      var it=arr[i]||{};
      var R=it.room||it;
      var a=R.owner||{};
      out.push({
        id:String(R.web_rid||''),
        uid:String(a.id_str||''),
        title:String(R.title||''),
        anchor:String(a.nickname||''),
        avatar:arr0(a.avatar_thumb)||arr0(a.avatar_larger),
        cover:arr0(R.cover),
        online:Number(q(R,'room_view_stats.display_value',0)||0)||0
      });
    }
    return JSON.stringify(out);
  };
  window.__dxExtractVideo=function(j){
    var arr=(j&&(j.data||j.aweme_list))||[];
    var out=[];
    for(var i=0;i<arr.length;i++){
      var it=arr[i]||{};
      var L=it.aweme_info||it;
      var a=L.author||{};
      var v=L.video||{};
      var c=(v.cover&&v.cover.url_list&&v.cover.url_list[0])||(v.origin_cover&&v.origin_cover.url_list&&v.origin_cover.url_list[0])||'';
      var p=(v.play_addr_h264&&v.play_addr_h264.url_list&&v.play_addr_h264.url_list[0])||(v.play_addr&&v.play_addr.url_list&&v.play_addr.url_list[0])||'';
      out.push({
        aweme_id:String(L.aweme_id||''),
        desc:L.desc||'',
        duration:Number(L.duration||0),
        cover:c,
        play:p,
        play_count:Number((L.statistics&&L.statistics.play_count)||0),
        nickname:a.nickname||'',
        sec_uid:a.sec_uid||''
      });
    }
    return JSON.stringify(out);
  };
  var x=new XMLHttpRequest();
  x.open('${method}', '${reqUrl.replace("'", "\\'")}', true);
  x.withCredentials=true;
  x.timeout=20000;
  function emit(s){
    var n=Math.ceil(s.length/$PIECE)||1;
    for(var k=0;k<n;k++){console.log('DX|'+(k+1)+'|'+n+'|'+s.slice(k*$PIECE,(k+1)*$PIECE));}
  }
  x.onload=function(){
    var s=x.responseText||'';
    var out='';
    var ex=mode===1?window.__dxExtractVideo:(mode===2?window.__dxExtractPartition:window.__dxExtract);
    try{ out=ex(JSON.parse(s)); }
    catch(e){ out='RAW:'+s.slice(0,3000); }
    emit(out);
  };
  x.onerror=function(){ emit('NET'); };
  x.ontimeout=function(){ emit('TIMEOUT'); };
  if('${method}'==='POST'){ x.setRequestHeader('Content-Type','application/x-www-form-urlencoded'); x.send('${b.replace("'", "\\'")}'); }
  else { x.send(); }
})();
        """.trimIndent()
    }
}
