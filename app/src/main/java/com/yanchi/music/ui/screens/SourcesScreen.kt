package com.yanchi.music.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.AuthPort
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.core.auth.LoginSpecs
import com.yanchi.music.core.source.SourceCatalog
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry

/**
 * 音源中心：已接入的源可以单独开关，需登录的源在这儿进内嵌浏览器登录，
 * 登录后 Cookie 落到 CookieStore，源发起请求时按域名取。
 */
@OptIn(ExperimentalLayoutApi::class)
/** Cookie 命中关键键，或登录页捡到的 token 条目里就有这个键（精确到「# 之后那一段」） */
private fun loggedIn(spec: com.yanchi.music.core.auth.LoginSpec): Boolean {
    if (spec.requiredKeys.any { com.yanchi.music.core.auth.CookieStore.hasKey(spec.cookieHost, it) }) return true
    return com.yanchi.music.core.auth.TokenStore.entriesOf(spec.sourceId).keys.any { entry ->
        val name = entry.substringAfterLast('#')
        spec.requiredKeys.any { name.equals(it, ignoreCase = true) || name.startsWith(it + "=") }
    }
}

@Composable
private fun CatalogChips(
    implementedProbe: Map<String, String>,
    onProbeImplemented: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // 上次的探测结论先从本地读回来，重启不再是白板
    val netProbe = remember {
        androidx.compose.runtime.mutableStateMapOf<String, String>().apply {
            putAll(com.yanchi.music.data.local.ProbeCache.all())
        }
    }
    var lastDetail by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SourceCatalog.all.groupBy { it.group }.forEach { (group, items) ->
            Text("$group · ${items.size}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items.forEach { entry ->
                    val done = entry.client in SourceCatalog.implementedClients
                    val rid = SourceCatalog.registryIdOf[entry.client]
                    val state = if (done) rid?.let { implementedProbe[it] } else netProbe[entry.client]
                    val mark = when {
                        state == null -> if (done) "✓ " else "· "
                        state.startsWith("✓") -> "✓ "
                        state.startsWith("△") -> "△ "
                        else -> "✗ "
                    }
                    val color = when {
                        state == null && !done -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        state == null -> MaterialTheme.colorScheme.primary
                        state.startsWith("✓") -> MaterialTheme.colorScheme.primary
                        state.startsWith("△") -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.error
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        // 光靠文字那 10px 高的框是点不中的：大拇指接触面 44dp 起步，
                        // 所以视觉上还是小字，热区撑到 44dp 高
                        modifier = Modifier
                            .height(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                when {
                                    done && rid != null -> onProbeImplemented(rid)
                                    entry.probeUrl != null -> scope.launch {
                                        lastDetail = "${entry.name}：探测中…"
                                        val r = probeHost(entry.probeUrl)
                                        netProbe[entry.client] = r
                                        com.yanchi.music.data.local.ProbeCache.put(entry.client, r)
                                        lastDetail = "${entry.name}：$r"
                                    }
                                    else -> lastDetail = "${entry.name}：" +
                                        (SourceCatalog.reasonOf[entry.client] ?: "未接入，也没有可探测的地址")
                                }
                            }
                            .padding(horizontal = 10.dp),
                    ) {
                        Text(mark, fontSize = 11.sp, color = color)
                        Text(entry.name, fontSize = 12.sp, color = color)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        if (lastDetail != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                lastDetail!!,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        Spacer(Modifier.height(2.dp))
        Text(
            "点已接入的名字，在这台手机上真搜一次；点没接入的，先看它卡在哪（网盘账号 / 签名 / OAuth / 连不上），再顺手探一次域名。" +
                "所有结论都是这台手机自己测出来的，不由服务器替它下定论。",
            fontSize = 10.sp,
            lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
        )
    }
}

/** 在手机本机对单个源真搜一次，返回给人看的结论 */
private suspend fun probeSource(src: com.yanchi.music.data.source.MusicSource): String {
    val t0 = System.currentTimeMillis()
    return try {
        val list = kotlinx.coroutines.withTimeoutOrNull(9000) { src.search("周杰伦 晴天", 0, 10) }
            ?: return "✗ 超时"
        val ms = System.currentTimeMillis() - t0
        if (list.isEmpty()) "✓ 通但 0 条 · ${ms}ms" else "✓ ${list.size} 条 · ${ms}ms"
    } catch (e: Throwable) {
        "✗ " + (e.message ?: e.javaClass.simpleName).take(40)
    }
}

/**
 * 只在手机本机测「这个站能不能连上」：先解析域名，再按 IPv4 优先逐个地址试 TCP，
 * 通了才发一次 HTTP HEAD 看状态码。不做接口调用，也不让服务器替手机下结论。
 */
private suspend fun probeHost(url: String): String = withContext(Dispatchers.IO) {
    val u = runCatching { java.net.URL(url) }.getOrNull()
        ?: return@withContext "✗ 地址不合法"
    val host = u.host
    val port = if (u.protocol == "https") 443 else 80
    val addrs = runCatching { java.net.InetAddress.getAllByName(host) }.getOrNull()
    if (addrs.isNullOrEmpty()) return@withContext "✗ 域名解析不了"
    val v4: List<java.net.InetAddress> = addrs.filter { it is java.net.Inet4Address }
    val ordered: List<java.net.InetAddress> = (if (v4.isEmpty()) addrs.toList() else v4).take(2)
    var tcpOk = false
    for (a in ordered) {
        val ok = runCatching {
            java.net.Socket().use { sock ->
                sock.connect(java.net.InetSocketAddress(a, port), 6000)
                true
            }
        }.getOrDefault(false)
        if (ok) { tcpOk = true; break }
    }
    if (!tcpOk) return@withContext "✗ 连不上（${addrs.size} 个地址都拒绝了，TCP 上不去）"
    runCatching {
        val conn = (u.openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 6000
            instanceFollowRedirects = false
            requestMethod = "HEAD"
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
        }
        val code = conn.responseCode
        conn.disconnect()
        when {
            code in 200..399 -> "✓ 网络通 · HTTP $code"
            code == 401 || code == 403 -> "△ 可达但要账号/签名 · HTTP $code"
            else -> "△ 网络通但被挡 · HTTP $code"
        }
    }.getOrElse { "✓ TCP 通（HTTP 那次没跑成）" }
}

@Composable
fun SourcesScreen(
    version: Int,
    onBack: () -> Unit,
    onOpenLogin: (LoginSpec) -> Unit,
) {
    val toggles = remember { mutableStateMapOf<String, Boolean>() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var probing by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // 登录态导入导出：换设备、重装、或者让别人帮着测，不用重新扫码一遍
    var showImport by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    // 登录态一有变化（登出 / 导入 / 抓取保存）就要让 remember 缓存失效，
    // 否则列表还显示导入前的状态（导入完仍全是「未登录」）
    var logoutTick by remember { mutableStateOf(0) }

    fun doExport(uri: android.net.Uri?) {
        val json = AuthPort.exportJson()
        if (uri != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            }.onSuccess {
                Toast.makeText(ctx, "已导出登录态 ${CookieStore.loggedHosts().size} 个域名", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(ctx, "写入失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
        // 文件之外再放一份到剪贴板：没法存文件时也能直接贴给对方
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.setPrimaryClip(ClipData.newPlainText("yanting-auth", json))
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> doExport(uri) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = runCatching {
                ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (text.isNullOrBlank()) {
                Toast.makeText(ctx, "文件读不到内容", Toast.LENGTH_SHORT).show()
            } else {
                val r = AuthPort.importText(text)
                Toast.makeText(ctx, r.message, Toast.LENGTH_LONG).show()
                if (r.ok) {
                    showImport = false
                    logoutTick++
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onBack() },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.ArrowBack, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface) }
            Spacer(Modifier.size(14.dp))
            Text("音源中心", fontSize = 30.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onBackground)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "关掉的源不参与搜索；登录类源用内嵌浏览器登录，只取 Cookie，不做模拟登录。" +
                "能不能用一律以这台手机的实测为准，服务端替它下结论没有意义。",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "导出登录态",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable {
                        exportLauncher.launch("yanting-auth.json")
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
            Text(
                "导入登录态",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable {
                        importText = ""
                        showImport = true
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                "复制全部登录态",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val json = AuthPort.exportJson()
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("yanting-auth", json))
                            Toast.makeText(ctx, "已复制 ${CookieStore.loggedHosts().size} 份登录态（JSON）", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(ctx, "没有已保存的登录态", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
        }
        Spacer(Modifier.height(16.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("已接入 · ${SourceRegistry.online().size} 个", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            Text(
                if (probing) "正在本机实测…" else "在本机实测一遍",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !probing) {
                        probing = true
                        probeResult = emptyMap()
                        scope.launch {
                            // 谁先测完谁先上屏：同时最多 4 个在跑，每出一条就刷一条，
                            // 不让用户盯着「正在实测」等全部跑完
                            coroutineScope {
                                val gate = Semaphore(4)
                                SourceRegistry.online().forEach { src ->
                                    launch(Dispatchers.IO) {
                                        gate.withPermit {
                                            val res = probeSource(src)
                                            withContext(Dispatchers.Main) {
                                                probeResult = probeResult + (src.id to res)
                                            }
                                        }
                                    }
                                }
                            }
                            probing = false
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        val onProbeOne: (String) -> Unit = { rid ->
            val src = SourceRegistry.byId(rid)
            if (src != null && !probing) {
                scope.launch {
                    val res = withContext(Dispatchers.IO) { probeSource(src) }
                    probeResult = probeResult + (rid to res)
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) {
            SourceRegistry.all().forEachIndexed { index, src ->
                val on = toggles[src.id] ?: SourceToggle.isEnabled(src.id)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(src.displayName, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            buildString {
                                // 以前这里对所有源写死「在线 · 直链实时解析」——那是句口气，
                                // 不是事实：要登录才能取流的源在未登录状态下根本拿不到直链。
                                // 现在按登录态说实话，实测结果仍然接在后面。
                                append(
                                    when {
                                        src.id == "local" -> "本地文件"
                                        else -> {
                                            val spec = com.yanchi.music.core.auth.LoginSpecs.every
                                                .firstOrNull { it.sourceId == src.id }
                                            val logged = spec != null && loggedIn(spec)
                                            when {
                                                spec == null -> "在线 · 直链实时解析"
                                                logged -> "已登录 · 直链实时解析"
                                                else -> "需登录才能取流 · 未登录"
                                            }
                                        }
                                    },
                                )
                                probeResult[src.id]?.let { append("  ·  "); append(it) }
                            },
                            fontSize = 11.sp,
                            color = probeResult[src.id]?.startsWith("✓")?.let {
                                if (it) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = on,
                        onCheckedChange = { checked ->
                            toggles[src.id] = checked
                            SourceToggle.setEnabled(src.id, checked)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = androidx.compose.ui.graphics.Color.White,
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    )
                }
                if (index != SourceRegistry.all().lastIndex) {
                    Box(Modifier.padding(start = 16.dp).height(1.dp).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant))
                }
            }
        }

        Spacer(Modifier.height(26.dp))
        LoginGroup(
            title = "已接入源的账号 · ${LoginSpecs.optionalSpecs.size} 个（可选）",
            hint = "这几个源不登录也能搜能播；登录只是解锁 VIP / 无损 / 更高码率。",
            specs = LoginSpecs.optionalSpecs,
            version = version + logoutTick,
            onOpenLogin = onOpenLogin,
            onLogoutTick = { logoutTick++ },
        )
        Spacer(Modifier.height(22.dp))
        LoginGroup(
            title = "账号与网盘 · ${LoginSpecs.all.size} 个",
            hint = "夸克网盘登录后 Cookie 立即落地，解析器接上就能取流；汽水要抖音登录，千千要 91q 的 access_token。",
            specs = LoginSpecs.all,
            version = version + logoutTick,
            onOpenLogin = onOpenLogin,
            onLogoutTick = { logoutTick++ },
        )
        Spacer(Modifier.height(30.dp))
        val (ready, blocked, rest) = SourceCatalog.stats()
        Text("全清单对照 · ${SourceCatalog.all.size} 个", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(4.dp))
        val groupCount = SourceCatalog.all.groupBy { it.group }
            .entries.joinToString(" + ") { "${it.key} ${it.value.size}" }
        Text(
            "对齐 musicdl 2.14.2：$groupCount。能直接搜能播 $ready 个，" +
                "另外 $blocked 个每一条都写明了卡在哪：$rest 个待重测。",
            fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        CatalogChips(implementedProbe = probeResult, onProbeImplemented = onProbeOne)
        Spacer(Modifier.height(26.dp))
        Spacer(Modifier.height(40.dp))
    }

    if (showImport) {
        AlertDialog(
            onDismissRequest = { showImport = false },
            title = { Text("导入登录态") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "贴进「导出登录态」得到的 JSON，或老格式的「# 域名 + Cookie 原文」。" +
                            "只写 Cookie 与 token，不碰密码。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it },
                        label = { Text("登录态内容") },
                        modifier = Modifier.fillMaxWidth().height(160.dp),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(ctx)?.toString()
                            if (!clip.isNullOrBlank()) importText = clip
                            else Toast.makeText(ctx, "剪贴板是空的", Toast.LENGTH_SHORT).show()
                        }) { Text("读剪贴板", fontSize = 12.sp) }
                        TextButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
                            Text("从文件选", fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val r = AuthPort.importText(importText)
                    Toast.makeText(ctx, r.message, Toast.LENGTH_LONG).show()
                    if (r.ok) {
                        showImport = false
                        logoutTick++
                    }
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { showImport = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun LoginGroup(
    title: String,
    hint: String,
    specs: List<LoginSpec>,
    version: Int,
    onOpenLogin: (LoginSpec) -> Unit,
    onLogoutTick: () -> Unit,
) {
    val ctx = LocalContext.current
    Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground)
    Spacer(Modifier.height(4.dp))
    Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(10.dp))
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) {
        specs.forEachIndexed { index, spec ->
            // 没实现的源不能给个能点的登录页糊弄人：登进去也放不出声，等于空按钮。
            // 例外是 standalone（夸克网盘）：账号先落地，解析器接上就能直接用
            val impl = SourceRegistry.byId(spec.sourceId) != null || spec.standalone
            val logged = remember(version, spec.sourceId) { loggedIn(spec) }
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = impl) { onOpenLogin(spec) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        spec.displayName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (impl) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                    Text(
                        when {
                            !impl -> "未接入 · 登录了也播不了，先别点"
                            spec.standalone && logged -> spec.loggedHint ?: "已登录 · 账号已落地，解析器接上即可取流"
                            spec.standalone -> if (spec.loggedHint != null)
                                "未登录 · 点击登录（登进去视频流才取得动）"
                            else "未登录 · 点击登录（解析器接上后直接用这份 Cookie）"
                            logged -> "已登录 · 点击可重新登录"
                            else -> "未登录 · 点击登录"
                        },
                        fontSize = 11.sp,
                        color = when {
                            !impl -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            logged -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (impl && logged) {
                    // 把这份登录态原文复制到剪贴板：方便用户自己核对，也方便贴给
                    // 开发者排查（cookie 等同于登录凭证，只在用户主动点时才复制）
                    Text(
                        "复制",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                val raw = CookieStore.cookieFor(spec.cookieHost).orEmpty()
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                                    as? android.content.ClipboardManager
                                if (raw.isNotBlank() && cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("cookie", raw))
                                    Toast.makeText(ctx, "已复制 ${spec.displayName} 的 Cookie", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(ctx, "这份 Cookie 是空的，请先重新登录", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Text(
                        "退出",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                CookieStore.clear(spec.cookieHost)
                                CookieStore.clear(spec.loginUrl)
                                onLogoutTick()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                if (impl) {
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (index != specs.lastIndex) {
                Box(Modifier.padding(start = 16.dp).height(1.dp).fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant))
            }
        }
    }
}
