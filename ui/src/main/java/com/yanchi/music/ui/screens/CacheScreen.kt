package com.yanchi.music.ui.screens

import com.yanchi.music.core.coroutines.io

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.core.webview.WebViewCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 一组缓存：名字 + 字节 + 里面的子目录明细 */
private data class CacheGroup(
    val label: String,
    var bytes: Long = 0L,
    var details: List<Pair<String, Long>> = emptyList(),
)

/**
 * 缓存管理。
 *
 * 以前是把 cacheDir 减掉 image_cache 全塞进「播放临时文件」，结果封面显示 0 B、
 * 剩下 144MB 全挂在一个看不懂的名下。现在按目录名字真分组：
 *   - 封面与图片：image_cache / coil / artwork
 *   - 播放缓存：exoplayer / media3 / player / download
 *   - 其他：剩下的（接口响应、临时文件等）
 * 每组下面都能展开看「到底是哪个目录占的」，数字全部现场量，不估。
 */
@Composable
fun CacheScreen(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var groups by remember { mutableStateOf<List<CacheGroup>>(emptyList()) }
    var total by remember { mutableStateOf(0L) }
    var browser by remember { mutableStateOf(0L) }
    var external by remember { mutableStateOf(0L) }
    var confirm by remember { mutableStateOf(false) }
    var lastCleared by remember { mutableStateOf(0L) }
    var expanded by remember { mutableStateOf<String?>(null) }

    suspend fun measure() {
        io {
            val cache = context.cacheDir
            val cover = CacheGroup("封面与图片")
            val play = CacheGroup("播放缓存")
            val other = CacheGroup("其他缓存")
            cache.listFiles()?.forEach { f ->
                val n = f.name.lowercase()
                val g = when {
                    n.contains("image") || n.contains("coil") || n.contains("artwork") -> cover
                    n.contains("exo") || n.contains("media3") || n.contains("player") ||
                        n.contains("video") || n.contains("download") -> play
                    else -> other
                }
                val size = sizeOf(f)
                g.bytes += size
                g.details = g.details + (f.name to size)
            }
            // 表情包是「小、长期复用」的，放在 filesDir/emote 而不是 cacheDir（系统会清 cache）
            val emoteRoot = java.io.File(context.filesDir, "emote")
            val emote = CacheGroup("表情缓存")
            emoteRoot.listFiles()?.forEach { f ->
                if (f.isFile) {
                    emote.details = emote.details + (f.name to f.length())
                } else {
                    var n = 0L
                    f.walkTopDown().forEach { if (it.isFile) n += it.length() }
                    emote.details = emote.details + ("${f.name}（表情包）" to n)
                }
                emote.bytes += if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            }
            external = sizeOf(context.externalCacheDir)
            browser = WebViewCache.size(context)
            groups = listOf(cover, play, emote, other).map { it.copy(details = it.details.sortedByDescending { d -> d.second }) }
            total = sourceTotal(cache) + external + browser + emote.bytes
        }
    }

    LaunchedEffect(Unit) { measure() }

    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 20.dp)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState()),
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
            Text("缓存管理", fontSize = 30.sp, fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onBackground)
        }
        Spacer(Modifier.height(18.dp))

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 18.dp, vertical = 18.dp),
        ) {
            Text(humanSize(total), fontSize = 34.sp, fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onSurface)
            Text("当前缓存占用", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))

            groups.forEach { g ->
                CacheRow(g.label, g.bytes, expandable = g.details.isNotEmpty(),
                    expanded = expanded == g.label) {
                    expanded = if (expanded == g.label) null else g.label
                }
                if (expanded == g.label) {
                    g.details.take(8).forEach { (name, size) ->
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 6.dp)) {
                            Text("· $name", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            Text(humanSize(size), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            CacheRow("外部缓存", external)
            Spacer(Modifier.height(10.dp))
            CacheRow("浏览器缓存", browser)
            Spacer(Modifier.height(10.dp))
            Text(
                "表情缓存是评论/弹幕里那些站上表情的原图（按码存 PNG，约 200 多张）；清掉只影响下次要重新下载。" +
                "浏览器缓存是登录页和网页用掉的磁盘缓存；清它不会让人退出登录，Cookie 和站点存储都保留。" +
                    "点上面每一行能展开，看是哪个目录在占地方。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "点清空只删缓存：收藏、历史、登录 Cookie 都留着。歌词也不在这里，它跟着数据走。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(18.dp))
        if (lastCleared > 0) {
            Text("已清掉 ${humanSize(lastCleared)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(10.dp))
        }
        Box(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.primary)
                .clickable(enabled = total > 0) { confirm = true }
                .padding(vertical = 15.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (total > 0) "清空缓存" else "没有可清的缓存",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = androidx.compose.ui.graphics.Color(0xFF1A0D00),
            )
        }
        Spacer(Modifier.height(70.dp))
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("清空缓存？") },
            text = { Text("会删掉封面图、播放缓存、表情包和浏览器缓存，下次打开会重新下载。收藏、历史、登录 Cookie 都不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    val before = total
                    scope.launch {
                        io {
                            clearChildren(context.cacheDir)
                            context.externalCacheDir?.let { clearChildren(it) }
                        }
                        // 表情包单独清（在 filesDir），清完下次打开评论会重新拉表 + 下图。
                        // 遍历注册表而不是点名两个类：以后加了站不用再回来改这里
                        com.yanchi.music.data.source.SourceRegistry.emotes().forEach { it.clear(context) }
                        withContext(Dispatchers.Main) { WebViewCache.clear(context) }
                        measure()
                        lastCleared = before
                    }
                }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun CacheRow(label: String, bytes: Long, expandable: Boolean = false, expanded: Boolean = false, onToggle: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().let { if (expandable) it.clickable { onToggle() } else it },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (expandable) "$label ${if (expanded) "▾" else "▸"}" else label,
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.weight(1f))
        Text(humanSize(bytes), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun sizeOf(file: File?): Long {
    if (file == null || !file.exists()) return 0L
    if (file.isFile) return file.length()
    return file.listFiles()?.sumOf { sizeOf(it) } ?: 0L
}

/** cacheDir 总量（含根下的散文件） */
private fun sourceTotal(dir: File): Long = sizeOf(dir)

private fun clearChildren(dir: File) {
    dir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
}

private fun humanSize(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> "%.2f MB".format(bytes / (1024.0 * 1024.0))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
}
