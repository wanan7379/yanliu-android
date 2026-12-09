package com.yanchi.music.core.webview

import android.content.Context
import android.webkit.WebView
import android.webkit.WebSettings
import com.yanchi.music.core.log.YLog
import java.io.File

/**
 * 内嵌浏览器的磁盘缓存，从「App 的缓存管理」里能看见、也能清掉。
 *
 * WebView 的缓存不在 cacheDir，而落在应用私有目录 `app_webview/` 下的几个子目录
 * （Cache、Code Cache、GPUCache、ScriptCache）。它们跟登录态住在同一个目录树里，
 * 所以这里**只统计和删除缓存子目录**，Cookies / Local Storage / Service Worker 存储
 * 一个都不动——清缓存不能把人清下线。
 *
 * 另外 `cacheDir` 里偶尔还有旧内核留下的 `webview*` 目录，一并算进去。
 */
object WebViewCache {

    /** 真正属于"缓存"、可以随手删的子目录；Cookies 与各种 Storage 不在其中 */
    private val CACHE_DIRS = listOf("Cache", "Code Cache", "GPUCache", "ScriptCache", "Service Worker/CacheStorage")

    private fun webViewRoots(context: Context): List<File> {
        val dirs = mutableListOf<File>()
        // 应用私有目录下的 app_webview
        runCatching {
            File(context.applicationInfo.dataDir, "app_webview").let { if (it.exists()) dirs += it }
        }
        // 旧内核 / 部分 ROM 会落在 cacheDir
        runCatching {
            context.cacheDir?.listFiles()
                ?.filter { it.isDirectory && it.name.startsWith("webview", ignoreCase = true) }
                ?.let { dirs += it }
        }
        return dirs
    }

    /** 浏览器缓存占用（只算缓存子目录，不含登录态存储） */
    fun size(context: Context): Long = webViewRoots(context).sumOf { root ->
        CACHE_DIRS.sumOf { rel -> sizeOf(File(root, rel)) }
    }

    /** 清浏览器缓存：HTTP 磁盘缓存在主线程用 WebView.clearCache，剩下的子目录直接删 */
    fun clear(context: Context) {
        runCatching {
            WebView(context).apply {
                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                clearCache(true)
                clearFormData()
                destroy()
            }
        }.onFailure { YLog.w("cache", "WebView.clearCache 失败: ${it.message}") }

        webViewRoots(context).forEach { root ->
            CACHE_DIRS.forEach { rel ->
                val dir = File(root, rel)
                if (dir.exists()) {
                    val freed = sizeOf(dir)
                    runCatching { dir.deleteRecursively() }
                        .onSuccess { YLog.i("cache", "已删浏览器缓存 ${dir.name} ${freed}B") }
                        .onFailure { YLog.w("cache", "删 ${dir.name} 失败: ${it.message}") }
                }
            }
        }
    }

    private fun sizeOf(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { sizeOf(it) } ?: 0L
    }
}
