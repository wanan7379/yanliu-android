package com.yanchi.music.ui.screens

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.core.webview.WebViewCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 缓存管理：封面图缓存、播放临时文件各自占多少，全部现场量出来，不估。
 * 清的是 cacheDir 里的东西，收藏 / 历史 / Cookie / 登录状态一律不碰。
 */
@Composable
fun CacheScreen(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var total by remember { mutableStateOf(0L) }
    var cover by remember { mutableStateOf(0L) }
    var other by remember { mutableStateOf(0L) }
    var external by remember { mutableStateOf(0L) }
    var browser by remember { mutableStateOf(0L) }
    var confirm by remember { mutableStateOf(false) }
    var lastCleared by remember { mutableStateOf(0L) }

    suspend fun measure() {
        withContext(Dispatchers.IO) {
            val cache = context.cacheDir
            val imageCache = File(cache, "image_cache")
            cover = sizeOf(imageCache)
            other = sizeOf(cache) - cover
            external = sizeOf(context.externalCacheDir)
            // 登录页/网页用掉的那部分也要算进来，不然「清空缓存」清完数字不变
            browser = WebViewCache.size(context)
            total = sizeOf(cache) + external + browser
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
            Text("缓存管理", fontSize = 30.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Black,
                color = MaterialTheme.colorScheme.onBackground)
        }
        Spacer(Modifier.height(18.dp))

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 18.dp, vertical = 18.dp),
        ) {
            Text(
                text = humanSize(total),
                fontSize = 34.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Black,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text("当前缓存占用", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            CacheRow("封面与图片", cover)
            Spacer(Modifier.height(10.dp))
            CacheRow("播放临时文件", other)
            Spacer(Modifier.height(10.dp))
            CacheRow("外部缓存", external)
            Spacer(Modifier.height(10.dp))
            CacheRow("浏览器缓存", browser)
            Spacer(Modifier.height(10.dp))
            Text(
                "浏览器缓存是登录页和网页用掉的磁盘缓存；清它不会让人退出登录，" +
                    "Cookie 和站点存储都保留。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "点清空只删缓存：收藏、播放历史、登录 Cookie 都留着。歌词也不在这里，它跟着数据走。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(18.dp))
        if (lastCleared > 0) {
            Text(
                "已清掉 ${humanSize(lastCleared)}",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
            )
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
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = androidx.compose.ui.graphics.Color(0xFF1A0D00),
            )
        }
        Spacer(Modifier.height(70.dp))
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("清空缓存？") },
            text = { Text("会删掉封面图、播放临时文件和浏览器缓存，下次打开会重新下载。收藏、历史、登录 Cookie 都不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    val before = total
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            clearChildren(context.cacheDir)
                            context.externalCacheDir?.let { clearChildren(it) }
                        }
                        // WebView.clearCache 必须在主线程
                        withContext(Dispatchers.Main) { WebViewCache.clear(context) }
                        measure()
                        lastCleared = before
                    }
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun CacheRow(label: String, bytes: Long) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.weight(1f))
        Text(humanSize(bytes), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun sizeOf(file: File?): Long {
    if (file == null || !file.exists()) return 0L
    if (file.isFile) return file.length()
    return file.listFiles()?.sumOf { sizeOf(it) } ?: 0L
}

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
