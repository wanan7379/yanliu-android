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
import com.yanchi.music.core.auth.AuthPacker
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.core.auth.LoginSpecs
import com.yanchi.music.core.source.PrimarySource
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.screens.sources.LoginGroup
import com.yanchi.music.ui.screens.sources.ImportLoginDialog
import com.yanchi.music.ui.screens.sources.ImportSourceDialog
import com.yanchi.music.ui.screens.sources.LiveSourcesSection
import com.yanchi.music.ui.screens.sources.PrimarySlots
import com.yanchi.music.ui.screens.sources.SourceListSection
import com.yanchi.music.ui.screens.sources.loggedIn
import com.yanchi.music.ui.screens.sources.authStateOf

/**
 * 内容源：已接入的源可以单独开关，需登录的源在这儿进内嵌浏览器登录，
 * 登录后 Cookie 落到 CookieStore，源发起请求时按域名取。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SourcesScreen(
    version: Int,
    onBack: () -> Unit,
    onOpenLogin: (LoginSpec) -> Unit,
) {
    val toggles = remember { mutableStateMapOf<String, Boolean>() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    // 登录态导入导出：换设备、重装、或者让别人帮着测，不用重新扫码一遍
    var showImport by remember { mutableStateOf(false) }
    // 登录态一有变化（登出 / 导入 / 抓取保存）就要让 remember 缓存失效，
    // 否则列表还显示导入前的状态（导入完仍全是「未登录」）
    var logoutTick by remember { mutableStateOf(0) }
    // 源配置导入：一份 JSON 就是一个源，装完立刻可用，不用 adb push、不用重启
    var srcTick by remember { mutableStateOf(0) }
    var showSrcPanel by remember { mutableStateOf(false) }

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

    // 剪贴板放不下时要转成「存文件」，用状态过渡一下：copyAuth 里拿不到还没声明的 launcher
    var pendingExport by remember { mutableStateOf<String?>(null) }

    /**
     * 把登录态送进剪贴板：放得下原样给，放不下压一层，压完还放不下就引导存文件。
     *
     * 剪贴板是一次 Binder 事务，上限 1 MB，文本还按 UTF-16 算——2.6 MB 的登录态
     * 直接 `setPrimaryClip` 必抛 `TransactionTooLargeException`，点一下就闪退。
     */
    fun copyAuth(json: String, label: String, quiet: Boolean = false) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm == null) {
            if (!quiet) Toast.makeText(ctx, "这台设备没有剪贴板服务", Toast.LENGTH_SHORT).show()
            return
        }
        var text = json
        var packed = false
        if (text.length > AuthPacker.CLIP_LIMIT) {
            text = AuthPacker.pack(json)
            packed = true
        }
        if (text.length > AuthPacker.CLIP_LIMIT) {
            YLog.w(
                "auth",
                "$label 太大：原文 ${json.length} 字符，压完 ${text.length}，剪贴板放不下" +
                    "；体积明细 ${AuthPort.sizeReport()}",
            )
            Toast.makeText(
                ctx,
                "$label 有 ${json.length / 1000} 千字符，剪贴板放不下，请用「导出登录态」存成文件",
                Toast.LENGTH_LONG,
            ).show()
            if (!quiet) pendingExport = "yanting-auth.json"
            return
        }
        runCatching { cm.setPrimaryClip(ClipData.newPlainText("yanting-auth", text)) }
            .onSuccess {
                YLog.i(
                    "auth",
                    "$label 已复制 ${text.length} 字符${if (packed) "（压缩版 ${AuthPacker.ratio(json.length, text.length)}，粘贴回来自动还原）" else ""}",
                )
                if (!quiet) Toast.makeText(
                    ctx,
                    if (packed) "已复制压缩版（${text.length} 字符，粘回 App 会自动还原）"
                    else "已复制 ${CookieStore.loggedHosts().size} 份登录态（${text.length} 字符）",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            .onFailure {
                YLog.w("auth", "$label 复制失败：${it.message}")
                Toast.makeText(ctx, "复制失败：${it.message}，可改用导出文件", Toast.LENGTH_LONG).show()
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
        // 文件之外再放一份到剪贴板：没法存文件时也能直接贴给对方。静默——文件已经是主交付
        copyAuth(json, "导出登录态", quiet = true)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> doExport(uri) }

    androidx.compose.runtime.LaunchedEffect(pendingExport) {
        val name = pendingExport ?: return@LaunchedEffect
        pendingExport = null
        exportLauncher.launch(name)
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
                        copyAuth(AuthPort.exportJson(), "复制全部登录态")
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        PrimarySlots(onChanged = { srcTick++ }, tick = srcTick)
        Spacer(Modifier.height(16.dp))

        SourceListSection(tick = srcTick, toggles = toggles, authStates = authStates)

        LiveSourcesSection(tick = srcTick, toggles = toggles)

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
        ImportSourceDialog(
            onDismiss = { showSrcPanel = false },
            onRegistryChanged = { srcTick++ },
        )
    }
    if (showImport) {
        ImportLoginDialog(
            onDismiss = { showImport = false },
            onImported = { logoutTick++ },
        )
    }

    }
}
