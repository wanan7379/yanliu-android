package com.yanchi.music.ui.screens.sources

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.core.auth.AuthPort
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.source.decl.SourcePack

/*
 * 内容源页的两个「贴/选一份东西进来」的弹层：导入登录态、导入源配置。
 *
 * 从 `SourcesScreen` 里整块搬出来（第二刀）。好处是父级不再替它们持有
 * 「输入框里那点文本」「两个文件选择器」「已导入清单」这四份状态——
 * 那些状态只在这两个框活着的时候有意义，父级留着只是噪音。
 */

/**
 * 导入登录态。**只收 Cookie 与 token，不碰密码**；成功后回调 [onImported]，
 * 父级据此让登录态缓存失效（否则列表还显示导入前的状态）。
 */
@Composable
internal fun ImportLoginDialog(
    onDismiss: () -> Unit,
    onImported: () -> Unit,
) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }

    // 手机上从聊天/网盘里挑一份 json，比让人手贴一段 base64 现实
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val content = runCatching {
            ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (content.isNullOrBlank()) {
            Toast.makeText(ctx, "文件读不到内容", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        val r = AuthPort.importText(content)
        Toast.makeText(ctx, r.message, Toast.LENGTH_LONG).show()
        if (r.ok) {
            onImported()
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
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
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("登录态内容") },
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val clip = readClipboard(ctx)
                        if (clip.isNullOrBlank()) {
                            Toast.makeText(ctx, "剪贴板是空的", Toast.LENGTH_SHORT).show()
                        } else {
                            text = clip
                        }
                    }) { Text("读剪贴板", fontSize = 12.sp) }
                    TextButton(onClick = {
                        fileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    }) { Text("从文件选", fontSize = 12.sp) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val r = AuthPort.importText(text)
                Toast.makeText(ctx, r.message, Toast.LENGTH_LONG).show()
                if (r.ok) {
                    onImported()
                    onDismiss()
                }
            }) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 导入源配置：一份 JSON = 一个源，装完立刻可用，不用 adb push、不用重启。
 *
 * 同一个 id 再导入就是覆盖；签名写错会在导入时被自检挡下来（[SourcePack.importText] 里），
 * 不会装进去一个坏源。已导入的那些列在下面，点一下移除——移除出厂的会回退出厂配置。
 */
@Composable
internal fun ImportSourceDialog(
    onDismiss: () -> Unit,
    onRegistryChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    var imported by remember { mutableStateOf(SourcePack.importedIds(ctx)) }

    fun doImport(raw: String, source: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        SourcePack.importText(ctx, trimmed)
            .onSuccess { imp ->
                SourceRegistry.registerDeclared(imp.cfg)
                imported = SourcePack.importedIds(ctx)
                onRegistryChanged()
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

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                ?: error("打不开这个文件")
        }.onSuccess {
            doImport(it, uri.lastPathSegment ?: "file")
        }.onFailure {
            Toast.makeText(ctx, "读文件失败：${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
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
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("源配置 JSON") },
                    modifier = Modifier.fillMaxWidth().height(150.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val clip = readClipboard(ctx)
                        if (clip.isNullOrBlank()) {
                            Toast.makeText(ctx, "剪贴板是空的", Toast.LENGTH_SHORT).show()
                        } else {
                            text = clip
                        }
                    }) { Text("读剪贴板", fontSize = 12.sp) }
                    TextButton(onClick = {
                        fileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    }) { Text("从文件选", fontSize = 12.sp) }
                }
                if (imported.isNotEmpty()) {
                    Text("已导入（点一下移除）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    imported.forEach { id ->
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
                                        SourceRegistry.registerDeclared(builtin)
                                    }
                                    imported = SourcePack.importedIds(ctx)
                                    onRegistryChanged()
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
        confirmButton = { TextButton(onClick = { doImport(text, "paste") }) { Text("导入") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/** 读剪贴板纯文本；空/取不到返回 null（两个框的「读剪贴板」共用这一处） */
private fun readClipboard(ctx: Context): String? {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
    val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
    return clip?.takeIf { it.isNotBlank() }
}
