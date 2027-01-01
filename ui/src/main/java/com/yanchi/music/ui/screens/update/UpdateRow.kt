package com.yanchi.music.ui.screens.update

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.SourceFail
import com.yanchi.music.core.update.UpdateChecker
import com.yanchi.music.core.update.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class Latest(val code: Int) : UpdateState
    data class Found(val info: UpdateInfo) : UpdateState
    data class Downloading(val percent: Int) : UpdateState
    data class Ready(val file: File) : UpdateState
    data class Failed(val reason: String) : UpdateState
}

/**
 * 设置页的「检查更新」：走 GitHub Releases 的 latest 接口，下载 apk 后交给系统安装器。
 *
 * 进页面先静默查一次（不弹窗、只改右侧文字），点一下才弹详情 —— 否则每次进设置都挡一层对话框。
 * 下载落在 cacheDir：装完由系统清，失败重下也不会把用户空间撑大；这里还顺手删掉旧版本残留的包。
 */
@Composable
fun UpdateRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val info = remember { packageInfo(context) }
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }

    suspend fun check(silent: Boolean) {
        state = UpdateState.Checking
        state = try {
            val found = UpdateChecker.latest(info.code)
            if (found != null) UpdateState.Found(found) else UpdateState.Latest(info.code)
        } catch (e: SourceFail) {
            if (silent) UpdateState.Idle else UpdateState.Failed(e.message.orEmpty())
        } catch (e: Exception) {
            YLog.w("update", "检查更新失败：${e.message}")
            if (silent) UpdateState.Idle else UpdateState.Failed(e.message ?: "检查失败")
        }
    }

    LaunchedEffect(Unit) { check(silent = true) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                val s = state
                when {
                    s is UpdateState.Found -> Unit
                    s is UpdateState.Ready -> installApk(context, s.file)
                    else -> scope.launch { check(silent = false) }
                }
            }
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.SystemUpdate,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = "检查更新",
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = when (val s = state) {
                is UpdateState.Idle -> "v${info.name.substringBefore('-')}"
                is UpdateState.Checking -> "检查中…"
                is UpdateState.Latest -> "已是最新"
                is UpdateState.Found -> "发现 ${s.info.versionName}"
                is UpdateState.Downloading -> "下载 ${s.percent}%"
                is UpdateState.Ready -> "点击安装"
                is UpdateState.Failed -> "检查失败"
            },
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp),
        )
    }

    (state as? UpdateState.Found)?.let { found ->
        val target = found.info
        AlertDialog(
            onDismissRequest = { state = UpdateState.Latest(info.code) },
            title = { Text("发现新版本 ${target.versionName}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "当前 v${info.name.substringBefore('-')}（${info.code}）→ " +
                            "${target.versionName}（${target.versionCode}）",
                        fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (target.notes.isBlank()) {
                        Text(
                            "本次发布没有写更新说明。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        // 是 Markdown（`release.yml` 按提交生成），按块渲染：以前直接贴进 Text，
                        // 用户看到的是一排 `| 项 | 值 |` 和 `---`。
                        ReleaseNotesText(
                            notes = target.notes.take(4000),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("安装包 ${formatSize(target.sizeBytes)}", fontSize = 12.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    state = UpdateState.Downloading(0)
                    scope.launch {
                        try {
                            val file = try {
                                downloadApk(context, target, target.apkUrl) { pct ->
                                    state = UpdateState.Downloading(pct)
                                }
                            } catch (e: Exception) {
                                // GitHub 的 objects.githubusercontent.com 在国内常被掐，换镜像直链重下一次
                                YLog.w("update", "GitHub 下载失败（${e.message}），改走 Gitee 镜像")
                                state = UpdateState.Downloading(0)
                                downloadApk(context, target, UpdateChecker.mirrorApkUrl(target.tag)) { pct ->
                                    state = UpdateState.Downloading(pct)
                                }
                            }
                            state = UpdateState.Ready(file)
                            installApk(context, file)
                        } catch (e: Exception) {
                            YLog.w("update", "下载失败：${e.message}")
                            state = UpdateState.Failed(e.message ?: "下载失败")
                        }
                    }
                }) { Text("下载并安装") }
            },
            dismissButton = {
                TextButton(onClick = { state = UpdateState.Latest(info.code) }) { Text("以后再说") }
            },
        )
    }

    (state as? UpdateState.Downloading)?.let { d ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在下载") },
            text = {
                Column {
                    LinearProgressIndicator(
                        progress = { d.percent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("${d.percent}%，完成后会拉起系统安装器", fontSize = 12.sp)
                }
            },
            confirmButton = {},
        )
    }

    (state as? UpdateState.Failed)?.let { f ->
        AlertDialog(
            onDismissRequest = { state = UpdateState.Idle },
            title = { Text("更新失败") },
            text = { Text(f.reason, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = { state = UpdateState.Idle }) { Text("知道了") }
            },
        )
    }
}

private data class LocalVersion(val name: String, val code: Int)

private fun packageInfo(context: Context): LocalVersion = runCatching {
    val pi = context.packageManager.getPackageInfo(context.packageName, 0)
    LocalVersion(pi.versionName.orEmpty(), PackageInfoCompat.getLongVersionCode(pi).toInt())
}.getOrDefault(LocalVersion("-", 0))

private suspend fun downloadApk(
    context: Context,
    info: UpdateInfo,
    url: String,
    onProgress: (Int) -> Unit,
): File = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "update").apply { mkdirs() }
    dir.listFiles()?.forEach { if (it.name != "yanliu-${info.versionCode}.apk") it.delete() }
    val out = File(dir, "yanliu-${info.versionCode}.apk")
    com.yanchi.music.core.network.Http.call(url) { resp ->
        if (!resp.isSuccessful) throw IllegalStateException("下载失败：HTTP ${resp.code}")
        val total = resp.body.contentLength().takeIf { it > 0 } ?: info.sizeBytes
        resp.body.byteStream().use { input ->
            out.outputStream().use { os ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var lastPct = -1
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    os.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
        }
    }
    out
}

private fun installApk(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    YLog.i("update", "拉起系统安装器：${file.name}")
    context.startActivity(intent)
}

private fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> "大小未知"
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024f / 1024f)
    else -> "${bytes / 1024} KB"
}
