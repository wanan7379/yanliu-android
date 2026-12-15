package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences

/**
 * 域名探测结论的本地留档：以前只存在内存里，重启回落到「·」，
 * 等于每次开 App 都是白板。现在按 sourceId 存一条，带时间戳。
 */
object ProbeCache {
    private const val PREFS = "yanting_probe_cache"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** 只有结论串（"✓ 网络通 · HTTP 301" 这种），时间存在 "at:<id>" */
    fun all(): Map<String, String> =
        prefs.all.entries
            .filter { it.key.startsWith("p:") && it.value is String }
            .associate { it.key.removePrefix("p:") to (it.value as String) }

    fun put(sourceId: String, result: String) {
        prefs.edit()
            .putString("p:$sourceId", result)
            .putLong("at:$sourceId", System.currentTimeMillis())
            .apply()
    }

    fun at(sourceId: String): Long = prefs.getLong("at:$sourceId", 0L)
}
