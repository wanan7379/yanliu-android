package com.yanchi.music.core.source

import android.content.Context
import android.content.SharedPreferences

/**
 * 五个内容槽位，每一类都可以单独指定「主力源」。
 *
 * 以前这件事是写死的：搜索、取流、热歌都先问网易云（`priority("netease") = 0`），
 * 听书只认喜马拉雅、电台只认荔枝、视频只认 B 站。用户说得很明确——**网易云降级，不当主力**，
 * 并且允许「音乐 / 视频 / MV / 有声书 / 电台」各自换一个站当头。
 *
 * 槽位和 [MediaKind] 不是一一对应：MV 和视频在数据层都是视频类源，但对用户是两件事
 * （MV 是「按歌名搜 MV」，视频是「刷普通视频」），所以配置层分开存。
 */
enum class SourceSlot(val key: String, val label: String, val fallback: String) {
    /** 音乐：搜索、取流解析顺序、热歌/推荐池 */
    MUSIC("music", "音乐", "kugou"),

    /** 视频：搜索页「视频」与视频流 */
    VIDEO("video", "视频", "bilibili"),

    /** MV：搜索页「MV」与发现页 MV 分类 */
    MV("mv", "MV", "bilibili"),

    /** 有声书：听书分类、听书搜索 */
    AUDIOBOOK("audiobook", "有声书", "ximalaya"),

    /** 电台 / 播客：电台分类、电台搜索 */
    RADIO("radio", "电台", "lizhi"),

    /**
     * 直播：直播页的推荐流、分区与搜索排第一。
     *
     * 直播源不是 [com.yanchi.music.data.source.MusicSource]，所以这个槽**不进**
     * `SourceRegistry.candidates(slot)` / `kindOf(slot)` 那套媒体类映射，
     * 候选来自 `SourceRegistry.allLives()`（见内容源页的单独分支）。
     */
    LIVE("live", "直播", "bilibili"),
}

/**
 * 主力源偏好，落盘在 `yanting_primary`。
 *
 * 只存「用户显式选过」的槽位；没选过就回退到 [SourceSlot.fallback]。
 * 取源时还要再过一遍「这个源在这一类里、并且没被关掉」，两者都不满足时才让位给同类第一个源
 * ——配置写错、源被删、源被关，都不该让某一类内容变成空白。
 */
object PrimarySource {
    private const val PREFS = "yanting_primary"
    @Volatile private var prefs: SharedPreferences? = null

    /**
     * 内存镜像：key = [SourceSlot.key]。
     *
     * 读写都先走它、再落盘，有两个原因：
     * 1. 设置页点一下要**立刻**生效，不能等 `apply()` 的异步回写；
     * 2. 取源发生在 IO 线程和 Compose 组合里，重复读 `SharedPreferences` 可能拿到「刚写还没落盘」的旧值。
     */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun init(context: Context) {
        if (prefs == null) synchronized(this) {
            if (prefs == null) {
                val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                // 先把落盘的值灌进镜像，之后的读全走镜像
                p.all.forEach { (k, v) -> (v as? String)?.takeIf { it.isNotBlank() }?.let { cache[k] = it } }
                prefs = p
            }
        }
    }

    /** 这个槽位当前指定的源 id（可能是用户选的，也可能是默认值；不代表该源一定可用） */
    fun of(slot: SourceSlot): String = cache[slot.key] ?: slot.fallback

    fun isDefault(slot: SourceSlot): Boolean = !cache.containsKey(slot.key)

    fun set(slot: SourceSlot, sourceId: String) {
        if (sourceId.isBlank()) return
        cache[slot.key] = sourceId
        prefs?.edit()?.putString(slot.key, sourceId)?.apply()
    }

    /** 恢复默认：清掉这一项，回退到 fallback */
    fun reset(slot: SourceSlot) {
        cache.remove(slot.key)
        prefs?.edit()?.remove(slot.key)?.apply()
    }

    /** 单测用：清空内存镜像（不动已落盘的值） */
    fun clearCacheForTest() = cache.clear()
}
