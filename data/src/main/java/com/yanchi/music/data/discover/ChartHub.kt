package com.yanchi.music.data.discover

import com.yanchi.music.core.coroutines.io
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.PrimarySource
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 跨平台「热歌」与「推荐」的来源。
 *
 * 之前这两块只有网易云：
 * - `HotSongs` 拉网易云热歌榜（3778678）当进页曲库；
 * - `Recommend` 拉网易云推荐新音乐 + 随机榜。
 *
 * 问题是**同一批歌永远来自同一个站**：网易云没有版权的、或者用户平时在酷狗/QQ 听的，
 * 在热歌里一次都见不到。别的平台明明有榜，只是没人去问。
 *
 * 这里的做法不是「再加一个网易云式的硬编码函数」，而是问所有源「你有没有榜」：
 * 源自己申报（声明式写 `charts` 段），本对象负责三件事：
 *
 * 1. **并发去问**，每个源只问一个榜，失败当空——一个站挂掉不能把热歌整块拉空；
 * 2. **轮转混合**：按源轮流取歌，避免某个一次给 50 首的站把整页占满；
 * 3. **保住归属**：每首 `Song.sourceId` 仍是它自己的源，播放时按它取流，
 *    所以跨平台混排不会出现「用网易云的地址播酷狗的歌」。
 */
object ChartHub {

    private const val LOG = "chart"

    /** 一个源贡献的一段榜：榜名 + 曲目 */
    data class Slice(val sourceId: String, val chartId: String, val chartName: String, val songs: List<Song>)

    /**
     * 每个源取一段榜。
     *
     * @param perSource 每个源最多要几首
     * @param pick      给定这个源的榜列表，挑哪一个（默认第一个；「换一批」时随机挑）
     */
    suspend fun slices(
        perSource: Int = 12,
        sources: List<MusicSource>? = null,
        pick: (List<com.yanchi.music.data.model.ChartBrief>) -> com.yanchi.music.data.model.ChartBrief? = { it.firstOrNull() },
    ): List<Slice> = io {
        // sources 留了口子：单测要能指定「就问这两家」，不能靠全局注册表碰运气
        // 默认只问「主业是音乐」的源，并且主力源排第一：
        // 以前用的是 online()（含听书/视频站），榜单会为根本没榜的源空打一轮请求；
        // 更糟的是 B 站这类视频站会把自己的音频条目混进热歌池
        val sources = sources
            ?: SourceRegistry.primaryFirst(SourceSlot.MUSIC, SourceRegistry.enabledMusicSites())
        val out = ArrayList<Slice>(sources.size)
        // 逐个源并发问，但每个源内部是串行的：站点限流阀按域名算，一个源只发一次请求
        coroutineScope {
            val jobs = sources.map { src ->
                async {
                    runCatching {
                        val briefs = src.charts()
                        if (briefs.isEmpty()) return@runCatching null
                        val brief = pick(briefs) ?: return@runCatching null
                        val songs = src.chartSongs(brief.id, perSource)
                        if (songs.isEmpty()) {
                            YLog.w(LOG, "${src.id} 榜 ${brief.name} 空")
                            null
                        } else {
                            YLog.i(LOG, "${src.id} 榜 ${brief.name} -> ${songs.size} 首")
                            Slice(src.id, brief.id, brief.name, songs)
                        }
                    }.onFailure {
                        // 榜单失败不打扰用户，但一定要留痕：否则「热歌只有网易云」查不出是哪个源挂了
                        YLog.w(LOG, "${src.id} 榜失败：${it.message}")
                    }.getOrNull()
                }
            }
            jobs.awaitAll().filterNotNull().forEach { out += it }
        }
        out
    }

    /**
     * 热歌池：各源榜轮转混合，网易云排前（封面与歌词最稳），其余按源顺序交替。
     *
     * @param limit 总共要几首；0 表示不设上限
     */
    suspend fun hot(limit: Int = 36, sources: List<MusicSource>? = null): List<Song> {
        val slices = lead(slices(perSource = 12, sources = sources))
        if (slices.isEmpty()) return emptyList()
        return interleave(slices, limit)
    }

    /** 「换一批」：每个源随机挑一个榜，从榜里随机偏移截一段，避免每次都是同一批歌 */
    suspend fun shuffle(limit: Int = 24, sources: List<MusicSource>? = null): List<Song> = io {
        val slices = slices(perSource = 30, sources = sources) { briefs ->
            if (briefs.isEmpty()) null else briefs.random()
        }.map { s ->
            if (s.songs.size <= limit) s else {
                val offset = (0 until maxOf(1, s.songs.size - limit)).random()
                s.copy(songs = s.songs.drop(offset).take(limit))
            }
        }
        if (slices.isEmpty()) return@io emptyList<Song>()
        interleave(lead(slices), limit)
    }

    /**
     * 把「音乐主力源」那一段排到最前。
     *
     * 轮转混合的第一轮第一首就是主力源的歌——「音乐主力源」这个设置才有可见效果；
     * 以前是网易云天然排第一（榜单顺序就是注册顺序），用户要求网易云降级后不能再靠这个巧合。
     */
    private fun lead(slices: List<Slice>): List<Slice> {
        if (slices.size < 2) return slices
        // 注册表里查不到（单测直接传 sources、或源还没注册）时，仍然按用户配置的 id 排序：
        // 「主力源排第一」是配置的事实，不该因为注册表空就静默失效
        val want = SourceRegistry.primary(SourceSlot.MUSIC)?.id
            ?: PrimarySource.of(SourceSlot.MUSIC)
        return slices.sortedBy { if (it.sourceId == want) 0 else 1 }
    }

    /**
     * 轮转混合：第 1 轮每源取 1 首，第 2 轮每源再取 1 首……
     *
     * 这样既保证每个平台都露脸，又不会让「一次给 50 首」的站吃掉整页。
     * 去重按 `sourceId + id`：同一首在酷狗和 QQ 是两条不同的可播资源，不该互相顶掉。
     */
    private fun interleave(slices: List<Slice>, limit: Int): List<Song> {
        if (slices.isEmpty()) return emptyList()
        val seen = HashSet<String>(limit.coerceAtLeast(16) * 2)
        val out = ArrayList<Song>(if (limit > 0) limit else 64)
        val cursors = IntArray(slices.size)
        var progressed = true
        while (progressed && (limit <= 0 || out.size < limit)) {
            progressed = false
            for (i in slices.indices) {
                val s = slices[i]
                while (cursors[i] < s.songs.size) {
                    val song = s.songs[cursors[i]++]
                    if (seen.add(s.sourceId + "|" + song.id)) {
                        out += song
                        progressed = true
                        break
                    }
                }
                if (limit > 0 && out.size >= limit) break
            }
        }
        YLog.i(LOG, "热歌混合：${slices.size} 个源 ${slices.joinToString("/") { it.sourceId }} -> ${out.size} 首")
        return out
    }
}
