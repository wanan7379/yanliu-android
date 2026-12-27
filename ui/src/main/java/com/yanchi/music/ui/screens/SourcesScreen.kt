package com.yanchi.music.ui.screens

import com.yanchi.music.core.coroutines.io

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import com.yanchi.music.core.source.PrimarySource
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.source.decl.DeclarativeSource
import com.yanchi.music.data.source.decl.SourcePack

/**
 * 内容源：已接入的源可以单独开关，需登录的源在这儿进内嵌浏览器登录，
 * 登录后 Cookie 落到 CookieStore，源发起请求时按域名取。
 */
@OptIn(ExperimentalLayoutApi::class)
/**
 * 本地有没有该带的凭据。**这是事实，不是有效性**——以前界面把这一步当成「已登录」，
 * 于是 B 站/抖音这种服务端早已作废的 Cookie 也照样打绿点。
 * 现在判「能不能用」一律走 [AuthProbe]（问站点），这里只回答「有没有」。
 */
private fun loggedIn(spec: com.yanchi.music.core.auth.LoginSpec): Boolean =
    com.yanchi.music.core.auth.AuthProbe.hasCredentials(spec)

/** 已核验过的状态；没核验过就是 UNKNOWN，界面不许自己脑补成「已登录」 */
private fun authStateOf(
    spec: com.yanchi.music.core.auth.LoginSpec,
    states: Map<String, com.yanchi.music.core.auth.AuthProbe.Result>,
): com.yanchi.music.core.auth.AuthProbe.State =
    states[spec.sourceId]?.state
        ?: com.yanchi.music.core.auth.AuthProbe.cached(spec.sourceId)?.state
        ?: com.yanchi.music.core.auth.AuthProbe.quickState(spec)

/** 不同源拿什么词去试：听书站用书名，音源用歌名 */
private fun probeKeywordFor(id: String): String = when (id) {
    "lrts", "ximalaya", "qingting", "lizhi" -> "鬼吹灯"
    else -> "周杰伦 晴天"
}

/** 每个源的探针预算：要现签/要探多节点的给宽一点 */
private fun probeBudgetFor(id: String): Long = when (id) {
    "migu", "kugou", "fivesing", "jbsou", "netease", "soda" -> 18_000L
    else -> 9_000L
}

/** 在手机本机对单个源真搜一次，返回给人看的结论 */
private suspend fun probeSource(src: com.yanchi.music.data.source.MusicSource): String {
    // 视频站不能拿搜歌去探：抖音根本没有「按关键词搜歌」，拿「周杰伦 晴天」去问
    // 永远是空，界面上就写成「✓ 通但 0 条」——等于把「不支持」说成「没数据」。
    val videoOnly = com.yanchi.music.data.source.MediaKind.AUDIO !in src.kinds &&
        com.yanchi.music.data.source.MediaKind.VIDEO in src.kinds
    // 抖音不是搜索源：它的「试一下」等于让页面现签一次 feed，结论看条目数
    if (src.id == "soda") return probeDouyinFeed()
    val t0 = System.currentTimeMillis()
    // 9 秒对咪咕/酷狗这类要现签、要探多节点的源根本不够：实测咪咕第一遍超时、第二遍 6.4 秒回来。
    // 所以按源给预算（快的仍 9 秒，慢的给 18 秒），饿死式超时只在真的连不上时出现。
    val budget = probeBudgetFor(src.id)
    return try {
        val first = kotlinx.coroutines.withTimeoutOrNull(budget) {
            if (videoOnly) src.videoSearch("周杰伦", 0, 10) else src.search(probeKeywordFor(src.id), 0, 10)
        }
        // 超时再给一次机会：一次抖动不该在清单里留个「✗ 超时」的假结论
        val list = first ?: kotlinx.coroutines.withTimeoutOrNull(budget) {
            if (videoOnly) src.videoSearch("周杰伦", 0, 10) else src.search(probeKeywordFor(src.id), 0, 10)
        } ?: return "✗ 超时（${budget / 1000}s × 2）"
        val ms = System.currentTimeMillis() - t0
        if (list.isEmpty()) {
            // 懒人听书未登录时 body 里就是 485，search 按契约返回空；
            // 这时候写「✓ 通但 0 条」等于骗人，直接说清要登录
            val spec = com.yanchi.music.core.auth.LoginSpecs.every.firstOrNull { it.sourceId == src.id }
            if (spec != null && !loggedIn(spec)) "△ 需登录（未登录回 485） · ${ms}ms"
            else "✓ 通但 0 条 · ${ms}ms"
        } else "✓ ${list.size} ${if (videoOnly) "支" else "条"} · ${ms}ms"
    } catch (e: Throwable) {
        // 试一下的结果要说清是哪一类失败，别只把异常文案截 40 字贴上来
        val fail = com.yanchi.music.core.source.Fails.of(e)
        "✗ ${fail.kind.label} · " + fail.detail.take(40)
    }
}

/** 抖音：隐藏 WebView 里让页面自己算签名，拿回 tab/feed 的条目数 */
private suspend fun probeDouyinFeed(): String {
    val t0 = System.currentTimeMillis()
    val raw = kotlinx.coroutines.withTimeoutOrNull(25_000) {
        com.yanchi.music.data.source.douyin.DouyinWeb.feedJson(20)
    } ?: return "✗ 超时（现签要 10–20s）"
    val ms = System.currentTimeMillis() - t0
    val r = com.yanchi.music.data.source.douyin.DouyinFeed.parse(raw)
    return if (r.items.isEmpty()) "✗ feed 0 条（未登录或被风控） · ${ms}ms"
    else "✓ ${r.items.size} 条 · ${ms}ms"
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
    // 源配置导入：一份 JSON 就是一个源，装完立刻可用，不用 adb push、不用重启
    var srcTick by remember { mutableStateOf(0) }
    var srcImported by remember { mutableStateOf(SourcePack.importedIds(ctx)) }
    var showSrcPanel by remember { mutableStateOf(false) }
    var srcPanelText by remember { mutableStateOf("") }

    // 登录态体检结果：sourceId -> 服务端怎么回答的。空 = 还没问过。
    // 为什么要有这一层：用户视角只有两种状态「能用 / 不能用」，而「本地有 Cookie」既不代表能用、
    // 也不代表不能用。B 站 SESSDATA 时间戳写到 2027 却回 -100，抖音 sid_guard 过期半个月——
    // 只有真去问站点，绿点才不是一句谎话。
    val authStates = remember { androidx.compose.runtime.mutableStateMapOf<String, com.yanchi.music.core.auth.AuthProbe.Result>() }
    var authChecking by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(logoutTick, srcTick) {
        authChecking = true
        // 顺序问，不并发：这些接口（B站 nav / 懒人 getUserInfo）都是风控敏感的，
        // 一次体检不该把用户自己的账号打出 412
        com.yanchi.music.core.auth.LoginSpecs.every.forEach { spec ->
            if (!loggedIn(spec)) {
                authStates.remove(spec.sourceId)
                return@forEach
            }
            // force=false：10 分钟内的结论直接复用。进一次页面就打八个站太浪费，
            // 重登/导入时 AuthProbe 已经把那个源的缓存清掉了，下次必然重新问
            val r = runCatching {
                io { com.yanchi.music.core.auth.AuthProbe.check(spec) }
            }.getOrNull()
            if (r != null) authStates[spec.sourceId] = r
        }
        authChecking = false
    }

    fun doImportSource(text: String, source: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        SourcePack.importText(ctx, trimmed)
            .onSuccess { imp ->
                SourceRegistry.register(DeclarativeSource(imp.cfg))
                srcImported = SourcePack.importedIds(ctx)
                srcTick++
                Toast.makeText(
                    ctx,
                    "已${if (imp.replaced) "覆盖" else "新增"}「${imp.displayName}」（${imp.id}），马上能用",
                    Toast.LENGTH_LONG,
                ).show()
                YLog.i("sources", "导入源配置 $source → ${imp.id}")
            }
            .onFailure {
                Toast.makeText(ctx, "导入失败：${it.message}", Toast.LENGTH_LONG).show()
            }
    }

    // 选一份 json 文件直接装：手机上从聊天/网盘里挑，比 adb push 现实
    val srcFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                ?: error("打不开这个文件")
        }.onSuccess {
            doImportSource(it, uri.lastPathSegment ?: "file")
        }.onFailure {
            Toast.makeText(ctx, "读文件失败：${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun doExport(uri: android.net.Uri?) {
        // 导出前先看一眼体检结论：过期的那几个，导出去的就是一份「本地有、服务端不认」的旧快照。
        // 不说这一句，换台机器导进去还是登不上，用户只能再猜一轮。
        val stale = LoginSpecs.every.filter {
            com.yanchi.music.core.auth.AuthProbe.cached(it.sourceId)?.state ==
                com.yanchi.music.core.auth.AuthProbe.State.EXPIRED
        }.map { it.displayName }
        val json = AuthPort.exportJson()
        if (uri != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            }.onSuccess {
                val tail = if (stale.isEmpty()) "" else "；注意 ${stale.joinToString("、")} 的登录已过期，导出的仍是旧快照"
                Toast.makeText(
                    ctx,
                    "已导出登录态 ${CookieStore.loggedHosts().size} 个域名$tail",
                    if (stale.isEmpty()) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
                ).show()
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
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    ) {
        // 标题固定：31 个源一滚上去，「内容源」和返回键就没了
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onBack() },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.ArrowBack, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface) }
            Spacer(Modifier.size(14.dp))
            Text("内容源", fontSize = 30.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onBackground)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
        Spacer(Modifier.height(6.dp))
        var introOpen by remember { mutableStateOf(false) }
        Text(
            "关掉的源不参与搜索、视频流、MV 和热歌；登录类源用内嵌浏览器登录，只取 Cookie，不做模拟登录。" +
                if (introOpen) "能不能用一律以这台手机的实测为准，服务端替它下结论没有意义。" else "",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (introOpen) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable { introOpen = !introOpen },
        )
        Spacer(Modifier.height(8.dp))
        // 四个入口：以前为了不换行做成一行横滚，结果最右边那个被裁在屏幕外，
        // 等于把它藏起来了（用户截图里就是「复制全部…」半截）。四个都不宽，换行放得下就换行。
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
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
            Text(
                "导入源配置",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable {
                        srcPanelText = ""
                        showSrcPanel = true
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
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
        PrimarySlots(onChanged = { srcTick++ }, tick = srcTick)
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
                                // 抖音那一行要起 WebView 现签（10–20s），批量实测里跳过，
                                // 留着它自己的「试一下」按需跑
                                SourceRegistry.online().filter { it.id != "soda" }.forEach { src ->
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
        // 筛选：20+ 行平铺时最常问的就是「哪些还要登录」和「哪些能放视频」
        var srcFilter by remember { mutableStateOf("全部") }
        // 「直播」是一类独立能力（LiveSource，不是 MusicSource），以前只在「分类主力源」里露过一行，
        // 筛选 chip 和源列表里根本没有它 —— 用户想「只看能直播的源」无从下手。
        val filters = listOf("全部", "仅未登录", "音频", "视频", "有声书", "电台", "直播")
        // 31 个源平铺下来要滚好几屏，而日常真正会动的只有开着的那十来个。
        // 默认「只看已开启」，关掉的源折叠在「全部」里，需要时再切过去。
        var onlyEnabled by remember { mutableStateOf(true) }
        var srcQuery by remember { mutableStateOf("") }
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            filters.forEach { f ->
                val on = srcFilter == f
                Text(
                    text = f,
                    fontSize = 12.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (on) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .clickable { srcFilter = f }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = srcQuery,
                onValueChange = { srcQuery = it },
                placeholder = { Text("搜源名", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
            )
            val on = onlyEnabled
            Text(
                if (on) "只看已开启" else "全部 ${SourceRegistry.all().size} 个",
                fontSize = 12.sp,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onlyEnabled = !onlyEnabled }
                    .padding(horizontal = 11.dp, vertical = 7.dp),
            )
        }
        Spacer(Modifier.height(10.dp))

        // 需要登录但还没登的源：只有它才吃「仅未登录」这个筛子
        // 「仅未登录」这个筛子：没凭据的、以及**凭据已被服务端作废**的都算——这两种用户都得去登一次。
        // UNKNOWN 不算：有凭据、只是没验过，把它塞进来会让人以为登录没了。
        val needsLoginUnlogged = { id: String ->
            val spec = LoginSpecs.every.firstOrNull { it.sourceId == id }
            if (spec == null) false else when (authStateOf(spec, authStates)) {
                com.yanchi.music.core.auth.AuthProbe.State.ABSENT,
                com.yanchi.music.core.auth.AuthProbe.State.EXPIRED -> true
                else -> false
            }
        }
        // srcTick 一变（导入/移除源配置）就重新取一遍注册表，列表当场变
        val allSources = remember(srcTick) { SourceRegistry.all() }
        // 哪些 id 带直播能力：同一 id 的直播源与音乐源共用同一个开关，所以不新开一行，
        // 只在原来那一行的类别里补一个「直播」
        val liveIds = remember(srcTick) { SourceRegistry.allLives().map { it.id }.toSet() }
        val shownSources = allSources.filter { src ->
            val srcOn = toggles[src.id] ?: SourceToggle.isEnabled(src.id)
            (if (onlyEnabled) srcOn else true) &&
                (srcQuery.isBlank() ||
                    src.displayName.contains(srcQuery.trim(), ignoreCase = true) ||
                    src.id.contains(srcQuery.trim(), ignoreCase = true)) &&
            when (srcFilter) {
                "仅未登录" -> needsLoginUnlogged(src.id)
                "音频" -> com.yanchi.music.data.source.MediaKind.AUDIO in src.kinds
                "视频" -> com.yanchi.music.data.source.MediaKind.VIDEO in src.kinds
                "有声书" -> com.yanchi.music.data.source.MediaKind.AUDIOBOOK in src.kinds
                "电台" -> com.yanchi.music.data.source.MediaKind.RADIO in src.kinds
                // 直播能力挂在不看开关的 allLives 上：关掉的源也要能被筛出来，才找得到它在哪开
                "直播" -> liveIds.contains(src.id)
                else -> true
            }
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) {
            if (shownSources.isEmpty()) {
                Text(
                    "这里没有源（关掉「只看已开启」或换个条件试试）",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
            }
            shownSources.forEachIndexed { index, src ->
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
                                        // 这两个源的「一句话状态」不能套通用模板：
                                        // 抖音没有关键词搜索、懒人只有登录后才有得搜，
                                        // 写成「直链实时解析」会让人以为能当普通音源用
                                        src.id == "soda" -> {
                                            val spec = com.yanchi.music.core.auth.LoginSpecs.every
                                                .firstOrNull { it.sourceId == "soda" }
                                            val st = spec?.let { authStateOf(it, authStates) }
                                            when (st) {
                                                com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                                    "视频推荐流 · 页面内现签（不搜歌）"
                                                com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                                    "视频推荐流 · 抖音登录已过期，现签会被挡"
                                                else -> "视频推荐流 · 未登录，现签可能被挡"
                                            }
                                        }
                                        src.id == "lrts" -> {
                                            val spec = com.yanchi.music.core.auth.LoginSpecs.every
                                                .firstOrNull { it.sourceId == "lrts" }
                                            val st = spec?.let { authStateOf(it, authStates) }
                                            when (st) {
                                                com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                                    "有声书 · 搜索/章节 HTTP，直链网页现签"
                                                com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                                    "有声书 · 登录已过期，搜索会回 485"
                                                else -> "有声书 · 需登录才能搜（未登录回 485）"
                                            }
                                        }
                                        else -> {
                                            // 借登录态的源（夸克分享站）：自己站内没账号，取流全看用户的夸克网盘。
                                            // 这句必须先于 noLoginNote——否则界面还在说「免登录 · 站内无账号」，
                                            // 用户照着点，搜到歌、一播 401，只会认为 App 坏了。
                                            val needs = (src as? com.yanchi.music.data.source.decl.DeclarativeSource)
                                                ?.needsLoginSourceId
                                            val spec = if (needs != null)
                                                com.yanchi.music.core.auth.LoginSpecs.every
                                                    .firstOrNull { it.sourceId == needs }
                                            else com.yanchi.music.core.auth.LoginSpecs.every
                                                .firstOrNull { it.sourceId == src.id }
                                            val st = spec?.let { authStateOf(it, authStates) }
                                            val who = spec?.displayName ?: needs.orEmpty()
                                            when {
                                                needs != null && st == com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                                    "已登录 $who · 转存后取直链"
                                                needs != null && st == com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                                    "$who 登录已过期 · 去上方重登"
                                                needs != null && st == com.yanchi.music.core.auth.AuthProbe.State.ABSENT ->
                                                    "需登录 $who 才能取流（登录入口见上方）"
                                                needs != null -> "需登录 $who · 登录态未核验"
                                                spec == null ->
                                                    com.yanchi.music.core.auth.LoginSpecs.noLoginNote(src.id)
                                                        ?: "免登录 · 直链实时解析"
                                                st == com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                                    "已登录 · 直链实时解析"
                                                st == com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                                    "登录已过期 · 点账号栏重登后再用"
                                                spec.optional -> "免登录可用 · 登录能解锁 VIP/无损"
                                                else -> "需登录才能取流 · 未登录"
                                            }
                                        }
                                    },
                                )
                                // 类别标签挪到副标题里：以前它在右侧独占一格，把副标题挤成两行，
                                // 一行源就顶到 100dp 高，三十个源滚半天。一个源可以同时是
                                // 「有声书·电台」（蜻蜓），所以这里是集合不是单选。
                                if (src.id != "local") {
                                    append("  ·  ")
                                    append(src.kinds.sortedBy { it.ordinal }.joinToString("·") { it.label })
                                    if (src.id in liveIds) append("·直播")
                                }
                                probeResult[src.id]?.let { append("  ·  "); append(it) }
                            },
                            fontSize = 11.sp,
                            color = probeResult[src.id]?.startsWith("✓")?.let {
                                if (it) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // 这一行单独试一次：跑一条固定关键词，绿=搜到几条、红=为什么不行
                    if (src.id != "local") {
                        Text(
                            text = if (probeResult[src.id]?.startsWith("✓") == true) "重试" else "试一下",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                .clickable(enabled = !probing) {
                                    scope.launch {
                                        val res = io { probeSource(src) }
                                        probeResult = probeResult + (src.id to res)
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                        Spacer(Modifier.width(8.dp))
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
                if (index != shownSources.lastIndex) {
                    Box(Modifier.padding(start = 16.dp).height(1.dp).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant))
                }
            }
        }

        // 纯直播源（虎牙、斗鱼）：它们不是 MusicSource，进不了上面那张表，
        // 但用户得在同一个地方能关掉它们——不然「关掉某个站」这件事在直播上做不到。
        // B 站不在这里：它本来就是音乐/视频源，跟直播共用同一个开关，上面那行已经能关。
        val liveOnly = remember(srcTick) {
            val musicIds = allSources.map { it.id }.toSet()
            SourceRegistry.allLives().filter { it.id !in musicIds }
        }
        if (liveOnly.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                "直播源 · ${liveOnly.size} 个",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                // 显式给色：这块以前没写 color，直接放在 Column 里，
                // 拿到的是 Compose 兜底的 Color.Black，深色底上就是一行几乎看不见的黑字
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
            Text(
                "这几种只有直播能力，不进搜索和热歌池；关掉后直播页只用剩下的源。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                liveOnly.forEachIndexed { index, ls ->
                    val on = toggles[ls.id] ?: SourceToggle.isEnabled(ls.id)
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                ls.liveName, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                buildString {
                                    append("只有直播")
                                    if (!ls.nativePlay) append(" · 取流未接通，进房走网页")
                                    append(" · ${ls.id}")
                                },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = on,
                            onCheckedChange = { checked ->
                                toggles[ls.id] = checked
                                SourceToggle.setEnabled(ls.id, checked)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = androidx.compose.ui.graphics.Color.White,
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        )
                    }
                    if (index != liveOnly.lastIndex) {
                        Box(
                            Modifier.padding(start = 16.dp).height(1.dp).fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(26.dp))
        LoginGroup(
            title = "已接入源的账号 · ${LoginSpecs.optionalSpecs.size} 个（可选）",
            hint = "这几个源不登录也能用；登录只是解锁 VIP / 无损 / 更高码率，直播源则是解锁发言与高清档位。",
            specs = LoginSpecs.optionalSpecs,
            version = version + logoutTick,
            authStates = authStates,
            authChecking = authChecking,
            onOpenLogin = onOpenLogin,
            onLogoutTick = { logoutTick++ },
        )
        Spacer(Modifier.height(22.dp))
        LoginGroup(
            title = "账号与网盘 · ${LoginSpecs.all.size} 个",
            hint = "夸克网盘登录后 Cookie 立即落地，解析器接上就能取流；汽水要抖音登录，千千要 91q 的 access_token。",
            specs = LoginSpecs.all,
            version = version + logoutTick,
            authStates = authStates,
            authChecking = authChecking,
            onOpenLogin = onOpenLogin,
            onLogoutTick = { logoutTick++ },
        )
        Spacer(Modifier.height(30.dp))
        Spacer(Modifier.height(40.dp))
    }

    if (showSrcPanel) {
        AlertDialog(
            onDismissRequest = { showSrcPanel = false },
            title = { Text("导入源配置") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "一份 JSON = 一个源，格式见《砚听-声明式源》。同一个 id 再导入就是覆盖；" +
                            "签名写错会在导入时就被自检挡下来，不会装进去一个坏源。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = srcPanelText,
                        onValueChange = { srcPanelText = it },
                        label = { Text("源配置 JSON") },
                        modifier = Modifier.fillMaxWidth().height(150.dp),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(ctx)?.toString()
                            if (!clip.isNullOrBlank()) srcPanelText = clip
                            else Toast.makeText(ctx, "剪贴板是空的", Toast.LENGTH_SHORT).show()
                        }) { Text("读剪贴板", fontSize = 12.sp) }
                        TextButton(onClick = { srcFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
                            Text("从文件选", fontSize = 12.sp)
                        }
                    }
                    if (srcImported.isNotEmpty()) {
                        Text("已导入（点一下移除）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        srcImported.forEach { id ->
                            Text(
                                "· $id",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        SourcePack.removeImported(ctx, id)
                                        val builtin = SourcePack.builtin(ctx, id)
                                        if (builtin != null) {
                                            SourceRegistry.register(DeclarativeSource(builtin))
                                        }
                                        srcImported = SourcePack.importedIds(ctx)
                                        srcTick++
                                        Toast.makeText(
                                            ctx,
                                            if (builtin != null) "已移除 $id，回到出厂配置"
                                            else "已移除 $id（这个源要重启后才彻底消失）",
                                            Toast.LENGTH_LONG,
                                        ).show()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    doImportSource(srcPanelText, "paste")
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { showSrcPanel = false }) { Text("关闭") } },
        )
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
}

@Composable
private fun LoginGroup(
    title: String,
    hint: String,
    specs: List<LoginSpec>,
    version: Int,
    authStates: Map<String, com.yanchi.music.core.auth.AuthProbe.Result>,
    authChecking: Boolean,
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
            // 直播源（虎牙/斗鱼）不在音乐源注册表里，但它是真实现——登录页能开、Cookie 能落地，
            // 所以这里也要认它。0.23.2 之前只看 byId，这两家的登录入口直接被判成「未实现」变灰。
            val impl = SourceRegistry.byId(spec.sourceId) != null ||
                SourceRegistry.live(spec.sourceId) != null || spec.standalone
            // has = 本地有没有凭据（事实）；st = 服务端认不认（问出来的结论）。
            // 只有 st == LOGGED_IN 才敢写「已登录」，其余情况按事实说人话。
            val has = remember(version, spec.sourceId) { loggedIn(spec) }
            val st = authStateOf(spec, authStates)
            val detail = authStates[spec.sourceId]?.detail
                ?: com.yanchi.music.core.auth.AuthProbe.cached(spec.sourceId)?.detail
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
                            st == com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                (detail ?: "已登录 · 服务端已核验") + " · 点击可重新登录"
                            st == com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                (detail ?: "登录已过期") + " · 点这里重登"
                            st == com.yanchi.music.core.auth.AuthProbe.State.ABSENT ->
                                if (spec.standalone) "未登录 · 点击登录（登进去视频流才取得动）"
                                else "未登录 · 点击登录"
                            authChecking && has -> "核验中…（本地有凭据，正在问站点）"
                            has -> "凭据已保存 · 站点没有免签的验真接口，未核验"
                            else -> "未登录 · 点击登录"
                        },
                        fontSize = 11.sp,
                        color = when {
                            !impl -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            st == com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                MaterialTheme.colorScheme.primary
                            st == com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (impl && has) {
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

/**
 * 主力源选择弹窗里的一个候选项。
 *
 * 抽这一层是因为**直播源不是 [com.yanchi.music.data.source.MusicSource]**：
 * 音乐/视频/听书/电台的候选是 MusicSource，直播的是 LiveSource，两套类型但界面长得一样。
 * 把它们都削成 (id, 名字, 开关) 三元组，弹窗只认这个，不用为直播再抄一遍列表。
 */
private data class SlotPick(val id: String, val name: String, val enabled: Boolean)

/**
 * 分类主力源：音乐 / 视频 / MV / 有声书 / 电台 / 直播，各指定一个站当头。
 *
 * 候选来自 `SourceRegistry.candidates(slot)`（直播走 `allLives()`）——只列真正属于这一类的源，
 * 选不到「这站根本没有这类内容」。
 *
 * 交互换过一版：以前是「点一行 → 就地展开一排胶囊」。音乐一类二十多个候选，展开能把整张卡顶掉半屏，
 * 而且选完还得自己在胶囊里找哪个是当前那个。现在点一行弹一个居中的单选框，一行一个站、右边一个圈。
 * 关掉的站照样列出来但标「已关闭」——得让人看得见自己关了什么，
 * 不然只会觉得「我明明开过这家，列表里怎么没有」。
 * 选完立刻落盘，不设保存按钮：这类偏好改完就该马上生效。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrimarySlots(tick: Int, onChanged: () -> Unit) {
    var open by remember(tick) { mutableStateOf<SourceSlot?>(null) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("分类主力源", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            Text("点一行换", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            "搜索它排第一、热歌开头放它的榜、分类首屏也用它。",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SourceSlot.entries.forEach { slot ->
            // 直播源不是 MusicSource：候选来自 allLives()，显示名是 liveName，其余逻辑一模一样
            val live = slot == SourceSlot.LIVE
            val cands = remember(tick, slot) { if (live) emptyList() else SourceRegistry.candidates(slot) }
            val lives = remember(tick, slot) { if (live) SourceRegistry.allLives() else emptyList() }
            if (cands.isEmpty() && lives.isEmpty()) return@forEach
            val cur = remember(tick, slot) {
                if (live) PrimarySource.of(slot) else SourceRegistry.primary(slot)?.id ?: PrimarySource.of(slot)
            }
            val curName = remember(tick, slot, cur) {
                if (live) SourceRegistry.live(cur)?.liveName ?: cur
                else SourceRegistry.byId(cur)?.displayName ?: cur
            }
            // 指定的那个源被关掉（或被删掉）时会退回同类第一个源，这里必须说出来：
            // 否则用户看到的是「音乐主力源 = B站」，会以为自己从没选过、设置没保存
            val want = remember(tick, slot) { PrimarySource.of(slot) }
            val fellBack = cur != want
            // 退回来的原因有两种，说法不能混：指定的源「被关了」和「它根本不是这一类的站」
            val wantUsable = remember(tick, slot, want, lives) {
                if (live) lives.any { it.id == want } else cands.any { it.id == want }
            }
            val wantName = remember(tick, slot, want) {
                if (live) SourceRegistry.live(want)?.liveName ?: want
                else SourceRegistry.byId(want)?.displayName ?: want
            }
            Spacer(Modifier.height(9.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { open = slot }
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(slot.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
                Spacer(Modifier.width(10.dp))
                Text(
                    curName +
                        when {
                            !fellBack -> ""
                            wantUsable -> "（指定的「$wantName」没开）"
                            // 典型：旧版本把 B 站设成了音乐主力。B 站能搜到歌，但主业是视频，
                            // 现在不再接受它当音乐主力，得把原因写清楚，不然像设置被吞了
                            else -> "（「$wantName」不是${slot.label}站，已改用它）"
                        },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.Rounded.ChevronRight,
                    null,
                    Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    open?.let { slot ->
        SlotPickerDialog(
            slot = slot,
            tick = tick,
            onDismiss = { open = null },
            onPicked = { onChanged(); open = null },
        )
    }
}

/**
 * 选一个站当某一类的主力源。居中的单选框，跟系统设置里那种「选一项 → 关掉」的弹层一个手感。
 *
 * 候选多的类（音乐二十多个）在框内滚动，框本身限高，不让一次铺满整屏；
 * 关着的站不藏，标「已关闭」，选中它也算数——开关在下面列表里，选谁是另一件事。
 */
@Composable
private fun SlotPickerDialog(
    slot: SourceSlot,
    tick: Int,
    onDismiss: () -> Unit,
    onPicked: () -> Unit,
) {
    val picks: List<SlotPick> = remember(tick, slot) {
        if (slot == SourceSlot.LIVE) {
            SourceRegistry.allLives().map { SlotPick(it.id, it.liveName, SourceToggle.isEnabled(it.id)) }
        } else {
            SourceRegistry.candidates(slot).map { SlotPick(it.id, it.displayName, SourceToggle.isEnabled(it.id)) }
        }
    }
    val cur = remember(tick, slot) {
        if (slot == SourceSlot.LIVE) PrimarySource.of(slot)
        else SourceRegistry.primary(slot)?.id ?: PrimarySource.of(slot)
    }
    val isDef = remember(tick, slot) { PrimarySource.isDefault(slot) }
    val fallbackName = remember(tick, slot) {
        if (slot == SourceSlot.LIVE) SourceRegistry.live(slot.fallback)?.liveName ?: slot.fallback
        else SourceRegistry.byId(slot.fallback)?.displayName ?: slot.fallback
    }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val title = if (slot == SourceSlot.MV) "MV 主力源" else "${slot.label}主力源"

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth(0.84f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    // 吃掉点击，不让它冒到外面的 scrim 上去关框
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {}
                    .padding(top = 20.dp, bottom = 6.dp),
            ) {
                Text(
                    title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "搜索排第一、热歌开头放它的榜。点一下就会生效。",
                    fontSize = 11.sp,
                    color = dim,
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
                Spacer(Modifier.height(12.dp))
                LazyColumn(Modifier.heightIn(max = 372.dp)) {
                    items(picks, key = { it.id }) { pick ->
                        val on = pick.id == cur
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { PrimarySource.set(slot, pick.id); onPicked() }
                                .padding(horizontal = 22.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                pick.name,
                                fontSize = 14.sp,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (on) accent else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (!pick.enabled) {
                                Text("已关闭", fontSize = 10.sp, color = dim)
                                Spacer(Modifier.width(8.dp))
                            }
                            Box(
                                Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .border(1.5.dp, if (on) accent else dim.copy(alpha = 0.45f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (on) Box(Modifier.size(9.dp).clip(CircleShape).background(accent))
                            }
                        }
                        Box(
                            Modifier
                                .padding(start = 22.dp, end = 22.dp)
                                .height(1.dp)
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                if (!isDef) {
                    Text(
                        "恢复默认（$fallbackName）",
                        fontSize = 12.sp,
                        color = dim,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { PrimarySource.reset(slot); onPicked() }
                            .padding(horizontal = 22.dp, vertical = 13.dp),
                    )
                }
                Text(
                    "取消",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                )
            }
        }
    }
}
