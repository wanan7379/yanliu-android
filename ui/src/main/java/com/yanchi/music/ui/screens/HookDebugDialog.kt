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
 * 第五轮取证脚本：**只问登录这一件事，慢发分片保证不丢**。
 *
 * 第四轮真机（2026-12-30）跑出 `注入 "hooked3"` 但 40 秒后走的是 DyProbe 的兜底快照
 * （`40s 内没截到 feed`），脚本自己那条 15 秒 dump **一片都没回来** —— 一次连发三十多条
 * `console.log` 被 WebView 丢了。所以这一版把输出压到 5 片以内，并且**每片间隔 90ms**发。
 *
 * 只回答一个问题：这份 cookie 到底是「服务端不认」还是「我们参数拼错」。
 * 做法是同一个 `/webcast/user/me/`、同一份 cookie、打两次，只有指纹不同
 * （旧：宿主机 Chrome 134 / Linux x86_64；新：从 `navigator.userAgent` 推的真机 138 / Android）。
 * 顺带把页面**自己**那条 `/aweme/v1/web/query/user/` 与 `webcast/feed` 的真实回包截下来当对照。
 */
private val DEFAULT_LIVE_PROBE_JS = """
(function () {
  window.__yt_hooked = 1;
  var notes = [], resps = [];

  function isTarget(u) {
    u = String(u);
    return u.indexOf('/webcast/') >= 0 || u.indexOf('/aweme/v1/web/query/user') >= 0
      || u.indexOf('/aweme/v1/web/feed') >= 0;
  }
  function trim(s, n) { return String(s || '').replace(/\s+/g, ' ').slice(0, n || 150); }
  function path(u) {
    u = String(u);
    var i = u.indexOf('?');
    return i > 0 ? u.slice(0, i) : u;
  }

  var XO = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function (m, u) {
    try {
      if (isTarget(u) && resps.length < 12) {
        var self = this;
        self.addEventListener('load', function () {
          var b = '';
          try { b = (self.responseType === '' || self.responseType === 'text') ? self.responseText : '[非文本]'; } catch (e) { b = '[读不到]'; }
          resps.push('页面 ' + m + ' ' + path(u) + ' | ' + trim(b, 130));
        });
      }
    } catch (e) {}
    return XO.apply(this, arguments);
  };
  var F = window.fetch;
  if (F) {
    window.fetch = function (i, o) {
      var url = typeof i === 'string' ? i : ((i && i.url) || '');
      var p = F.apply(this, arguments);
      try {
        if (isTarget(url) && resps.length < 12) {
          p.then(function (r) {
            try {
              r.clone().text().then(function (t) { resps.push('页面 fetch ' + path(url) + ' | ' + trim(t, 130)); }).catch(function () {});
            } catch (e) {}
          }).catch(function () {});
        }
      } catch (e) {}
      return p;
    };
  }

  var ua = String(navigator.userAgent || '');
  var bv = (ua.match(/Chrome\/([\d.]+)/) || [])[1] || '';
  var osv = (ua.match(/Android ([\d.]+)/) || [])[1] || '';
  notes.push('视口 ' + window.innerWidth + 'x' + window.innerHeight
    + ' screen ' + (window.screen ? window.screen.width + 'x' + window.screen.height : '?')
    + ' Chrome ' + bv + ' Android ' + osv);

  var fpOld = {
    aid: '6383', app_name: 'douyin_web', live_id: '1', device_platform: 'web',
    language: 'zh-CN', enter_from: 'link_share', cookie_enabled: 'true',
    screen_width: '1440', screen_height: '900', browser_language: 'zh-CN',
    browser_platform: 'Linux x86_64', browser_name: 'Chrome',
    browser_version: '134.0.0.0', os_name: 'Linux', os_version: 'aarch64'
  };
  var fpNew = {
    aid: '6383', app_name: 'douyin_web', live_id: '1', device_platform: 'web',
    language: 'zh-CN', enter_from: 'link_share', cookie_enabled: 'true',
    screen_width: String(window.screen ? window.screen.width : window.innerWidth),
    screen_height: String(window.screen ? window.screen.height : window.innerHeight),
    browser_language: 'zh-CN', browser_platform: 'Linux aarch64', browser_name: 'Chrome WebView',
    browser_version: bv, os_name: 'Android', os_version: osv
  };
  function qs(fp) {
    var s = [], k;
    for (k in fp) s.push(k + '=' + encodeURIComponent(fp[k]));
    return s.join('&');
  }
  function me(name, fp) {
    var url = 'https://live.douyin.com/webcast/user/me/?' + qs(fp);
    return fetch(url, { credentials: 'include' })
      .then(function (r) {
        return r.text().then(function (t) {
          notes.push(name + ' HTTP ' + r.status + ' len=' + t.length + ' | ' + trim(t, 160));
        });
      })
      .catch(function (e) { notes.push(name + ' 失败 ' + trim(e && e.message, 60)); });
  }

  var chain = me('me@旧指纹', fpOld).then(function () { return me('me@真机指纹', fpNew); });

  setTimeout(function () {
    var text = '== 诊断 ==\n' + notes.join('\n')
      + '\n== 页面自己的回包 ' + resps.length + ' 条 ==\n' + (resps.slice(0, 4).join('\n') || '（无）');
    var per = 300, total = Math.ceil(text.length / per), i = 0;
    (function next() {
      if (i >= total) { document.title = 'YT|' + text.slice(0, 500); return; }
      console.log('YT|' + (i + 1) + '|' + total + '|' + text.slice(i * per, (i + 1) * per));
      i++;
      setTimeout(next, 90);
    })();
  }, 8000);

  return 'hooked4';
})()
""".trimIndent()
