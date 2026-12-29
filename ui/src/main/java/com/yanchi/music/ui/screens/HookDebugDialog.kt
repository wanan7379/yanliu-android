package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yanchi.music.data.source.douyin.DouyinWeb
import kotlinx.coroutines.launch

/**
 * 「抖音 Hook 调试」面板 —— 把 [DouyinWeb.probe] 这个台子重新摆出来。
 *
 * 它上一版被整段删掉了（`hookOpen` 全库没一处置 true，四个 DouyinHook 调用和一次 probe
 * 都躺在一段走不到的死代码里，收口直连时一起清了）。现在重新做成可见入口，理由很实在：
 * **抖音的 webcast 接口要 `a_bogus` 现签，宿主机没有现签能力，只能靠真机取证** ——
 * 就是这里跑一次、把原始响应拿回来。
 *
 * 两条与玄学无关的硬约束：
 *  - 起始页必须能换。`webcast` 的 CORS 只认直播域，起在 `www.douyin.com` 上跨域必被挡，
 *    所以直播取证要把起始页设成 `live.douyin.com`。
 *  - 结果靠 `console.log('YT|k|n|片段')` 分片回传（见 [com.yanchi.music.data.source.douyin.DyProbe]），
 *    页面忙或跳转时 `evaluateJavascript` 的返回值会丢，console 不会。
 */
@Composable
fun HookDebugDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    var pageUrl by remember { mutableStateOf("https://live.douyin.com/") }
    var js by remember { mutableStateOf(DEFAULT_LIVE_PROBE_JS) }
    var running by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf("") }
    val acc = Color(0xFFFF7A45)

    Dialog(
        onDismissRequest = { if (!running) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("抖音 Hook 调试", fontSize = 20.sp, fontWeight = FontWeight.Black)
                Spacer(Modifier.width(10.dp))
                Text(
                    "真机现签取证",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.45f),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    if (running) "跑中…" else "关闭",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (running) acc.copy(alpha = 0.5f) else acc,
                    modifier = Modifier
                        .clickable(enabled = !running) { onDismiss() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            Spacer(Modifier.height(10.dp))

            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = pageUrl,
                    onValueChange = { pageUrl = it.trim() },
                    label = { Text("起始页", fontSize = 11.sp) },
                    singleLine = true,
                    enabled = !running,
                    textStyle = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = js,
                    onValueChange = { js = it },
                    label = { Text("注入脚本（结果用 console.log('YT|k|n|片段') 分片回传）", fontSize = 11.sp) },
                    enabled = !running,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box2("跑一次（40 秒）", acc, enabled = !running) {
                        running = true
                        output = ""
                        scope.launch {
                            val text = runCatching { DouyinWeb.probe(js, 40, null, pageUrl) }
                                .getOrElse { "调用失败：${it.javaClass.simpleName} ${it.message}" }
                            output = text
                            running = false
                        }
                    }
                    Box2("复制结果", Color(0xFF7A7A82), enabled = output.isNotBlank()) {
                        clip.setText(AnnotatedString(output))
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    "结果",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                )
                Spacer(Modifier.height(6.dp))
                SelectionContainer {
                    Text(
                        output.ifBlank { "还没跑。跑完这里出原始响应，同一份也会落进运行日志（前缀 hook）。" },
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (output.isBlank()) 0.4f else 0.9f),
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun Box2(label: String, tint: Color, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (enabled) tint else tint.copy(alpha = 0.35f),
        modifier = Modifier
            .background(tint.copy(alpha = if (enabled) 0.12f else 0.05f), RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
    )
}

/**
 * 第二轮取证脚本：**抄页面自己的请求**，不再由我们猜参数。
 *
 * 上一轮（2026-12-30 04:49 真机）的结果说明了两件事：
 *  - `more_live` 拿到 `status_code: 0`，`data.room: []` —— a_bogus 是页面里 acrawler 补的，签名不是问题；
 *  - `partition/detail/header` 仍是 `10011 Request params error` —— 我们拼的那套参数不是它要的。
 * 所以这一轮改抓：hook 掉 XHR/fetch，滚到底让页面自己发「更多直播 / 分区」请求，
 * 再把真实 URL（带 a_bogus 与全部参数）连同页面上的分区链接、首屏文字一起带回来。
 */
private val DEFAULT_LIVE_PROBE_JS = """
(function () {
  var log = window.__yt_reqs = window.__yt_reqs || [];
  function rec(m, u) { try { log.push('REQ ' + m + ' ' + String(u)); } catch (e) {} }
  var XO = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function (m, u) { rec(m, u); return XO.apply(this, arguments); };
  var F = window.fetch;
  if (F) {
    window.fetch = function (i, o) {
      rec((o && o.method) || 'GET', typeof i === 'string' ? i : (i && i.url));
      return F.apply(this, arguments);
    };
  }
  var k = 0;
  var t = setInterval(function () {
    window.scrollTo(0, document.body ? document.body.scrollHeight : 9999);
    if (++k >= 4) clearInterval(t);
  }, 1200);
  setTimeout(function () {
    var reqs = (window.__yt_reqs || []).filter(function (x) { return String(x).indexOf('REQ ') === 0; });
    var links = [], as = document.querySelectorAll('a[href]');
    for (var i = 0; i < as.length && links.length < 20; i++) {
      var h = as[i].getAttribute('href') || '';
      if ((h.indexOf('partition') >= 0 || h.indexOf('category') >= 0 || h.indexOf('live.douyin.com') >= 0)
          && links.indexOf(h) < 0) links.push(h);
    }
    var text = '页面 ' + location.href
      + '\n\n== 捕获请求 ' + reqs.length + ' 条（末 25）==\n' + reqs.slice(-25).join('\n')
      + '\n\n== 分区相关链接 ==\n' + (links.join('\n') || '（页面里没有带 partition/category 的链接）');
    var per = 300, total = Math.ceil(text.length / per);
    for (var j = 0; j < total; j++) {
      console.log('YT|' + (j + 1) + '|' + total + '|' + text.slice(j * per, (j + 1) * per));
    }
    document.title = 'YT|' + text.slice(0, 600);
  }, 6500);
  return 'hooked';
})()
""".trimIndent()
