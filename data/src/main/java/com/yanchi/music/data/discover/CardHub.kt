package com.yanchi.music.data.discover

import com.yanchi.music.core.coroutines.io
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.ArtistHit
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.data.source.SourceRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 卡片（专辑 / 主播 / 电台 / 歌手）的跨源供给，和 [ChartHub] 一套思路。
 *
 * 以前这些卡是三份几乎一样的代码，散在 `SearchController` 和 `MusicViewModel` 里：
 *
 * ```kotlin
 * SourceRegistry.enabled(MediaKind.RADIO)
 *     .mapNotNull { src -> runCatching { src.albumCards(MediaKind.RADIO, q, 6) }.getOrNull() }
 *     .flatten()
 * ```
 *
 * 同一段东西每处再抄一遍，后果不是「代码丑」，是三处行为不一样：
 * 有的 `getOrNull()` 有的 `getOrDefault()`，有的顺手 `distinctBy { it.id }`、有的没有；
 * 顺序永远是源的注册顺序，一个给满 6 张就 6 张连排，别的源被挤到看不见；
 * 也没有任何一处记下来「哪个源这次没交卡」——卡少了只能靠数。
 *
 * 现在统一成一句：[albums] / [artists] / [feed]。它们做四件事：
 * 1. 按 `kind` + 用户开关取源（关掉的源不参与）；
 * 2. 各源**并发**问一次，失败只留痕不抛（一家挂了不该让整页空）；
 * 3. **轮转混合**：第 1 轮每源取 1 张，第 2 轮再各取 1 张……多平台都露脸；
 * 4. 去重键带源：不同平台的同名专辑是两条不同的可点资源，不能互相顶掉。
 *
 * 卡的**归属**仍然是各家自己的 `sourceId`，点进详情时按它分派（`albumDetail`）。
 */
object CardHub {

    private const val LOG = "card"

    /**
     * 专辑 / 主播 / 电台卡。
     *
     * @param kind      要哪一类：`AUDIO` 专辑、`AUDIOBOOK` 听书专辑、`RADIO` 主播与电台
     * @param keyword   搜索词；发现页「换一批」传空串
     * @param size      总共要几张
     * @param perSource 每个源最多出几张（默认 6：一屏三列两行）
     * @param sources   参与聚合的源；默认按 `kind` 与开关取。单测可显式传，避免污染注册表
     */
    /**
     * 默认参与聚合的源：按类取、并且**把这一类的主力源排第一**。
     *
     * 综合页的专辑/主播/歌手卡以前只按注册顺序轮转，用户把喜马拉雅设成听书主力，
     * 卡片第一张仍然是别的站——「主力源」在卡片这一块等于没生效。
     */
    fun defaultSources(kind: com.yanchi.music.data.source.MediaKind): List<MusicSource> {
        val slot = when (kind) {
            com.yanchi.music.data.source.MediaKind.AUDIO -> SourceSlot.MUSIC
            com.yanchi.music.data.source.MediaKind.AUDIOBOOK -> SourceSlot.AUDIOBOOK
            com.yanchi.music.data.source.MediaKind.RADIO -> SourceSlot.RADIO
            com.yanchi.music.data.source.MediaKind.VIDEO -> SourceSlot.VIDEO
        }
        val pool = if (kind == com.yanchi.music.data.source.MediaKind.AUDIO) {
            SourceRegistry.enabledSongSources()
        } else {
            SourceRegistry.enabled(kind)
        }
        return SourceRegistry.primaryFirst(slot, pool)
    }

    suspend fun albums(
        kind: MediaKind,
        keyword: String,
        size: Int = 12,
        perSource: Int = 6,
        sources: List<MusicSource> = defaultSources(kind),
    ): List<AlbumHit> = io {
        if (sources.isEmpty()) return@io emptyList<AlbumHit>()
        val slices = coroutineScope {
            sources.map { src ->
                async {
                    runCatching { src.albumCards(kind, keyword, perSource) }
                        .onFailure { YLog.w(LOG, "${src.id} 的 ${kind.name} 卡失败：${it.message}") }
                        .getOrDefault(emptyList())
                        .also { if (it.isEmpty() && keyword.isNotBlank()) YLog.i(LOG, "${src.id} 的 ${kind.name} 卡为空：$keyword") }
                }
            }.awaitAll()
        }
        val out = interleave(slices, { it.sourceId + "|" + it.kind + "|" + it.id }, size)
        YLog.i(
            LOG,
            "卡 ${kind.name}「$keyword」: ${slices.count { it.isNotEmpty() }}/${sources.size} 个源 -> ${out.size} 张" +
                out.map { it.sourceId }.distinct().takeIf { it.isNotEmpty() }?.let { "（${it.joinToString("/")}）" }.orEmpty(),
        )
        out
    }

    /**
     * 歌手卡。
     *
     * 现在只有网易云会交（`artistCards` 只有它实现），所以这里天然只有一家。
     * **将来接入第二家时**：`ArtistHit` 必须补 `sourceId`，并让 `openArtist` 按源分派——
     * 否则会出现「卡片点进去查不到人」这种看起来像 Bug、其实是缺字段的事。
     */
    suspend fun artists(
        keyword: String,
        size: Int = 6,
        perSource: Int = 6,
        sources: List<MusicSource> = defaultSources(MediaKind.AUDIO),
    ): List<ArtistHit> = io {
        if (sources.isEmpty()) return@io emptyList<ArtistHit>()
        val slices = coroutineScope {
            sources.map { src ->
                async {
                    runCatching { src.artistCards(keyword, perSource) }
                        .onFailure { YLog.w(LOG, "${src.id} 的歌手卡失败：${it.message}") }
                        .getOrDefault(emptyList())
                }
            }.awaitAll()
        }
        interleave(slices, { it.id + "|" + it.name }, size)
    }

    /**
     * 发现页「换一批」：主播 / 电台 / 听书专辑的默认流。
     *
     * 和 [albums] 的区别只在 `page`：交给源自己去翻（`albumFeed(kind, page, size)`），
     * 源不实现 `albumFeed` 时基类会退回 `albumCards(kind, "", size)`，
     * 所以「没有默认流」的源照样能交第一批，只是下一页还是同一批——这是源的事实，不是这里吞掉。
     */
    suspend fun feed(
        kind: MediaKind,
        page: Int = 0,
        size: Int = 12,
        perSource: Int = 12,
        sources: List<MusicSource> = defaultSources(kind),
    ): List<AlbumHit> = io {
        if (sources.isEmpty()) return@io emptyList<AlbumHit>()
        val slices = coroutineScope {
            sources.map { src ->
                async {
                    runCatching { src.albumFeed(kind, page, perSource) }
                        .onFailure { YLog.w(LOG, "${src.id} 的 ${kind.name} 流失败（p$page）：${it.message}") }
                        .getOrDefault(emptyList())
                }
            }.awaitAll()
        }
        val out = interleave(slices, { it.sourceId + "|" + it.kind + "|" + it.id }, size)
        YLog.i(LOG, "流 ${kind.name} p$page: ${slices.count { it.isNotEmpty() }}/${sources.size} 个源 -> ${out.size} 张")
        out
    }

    /**
     * 轮转混合 + 按 key 去重。
     *
     * 第 1 轮每个源取 1 张，第 2 轮再各取 1 张，直到凑够 [limit] 或全部取空。
     * 这样「一次给 6 张」和「一次给 1 张」的源在首屏权重一致，不会一家把屏占满。
     */
    private fun <T> interleave(slices: List<List<T>>, key: (T) -> String, limit: Int): List<T> {
        if (slices.isEmpty()) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<T>(if (limit > 0) limit else 24)
        val cursors = IntArray(slices.size)
        var progressed = true
        while (progressed && (limit <= 0 || out.size < limit)) {
            progressed = false
            for (i in slices.indices) {
                val list = slices[i]
                while (cursors[i] < list.size) {
                    val item = list[cursors[i]++]
                    if (seen.add(key(item))) {
                        out += item
                        progressed = true
                        break
                    }
                }
                if (limit > 0 && out.size >= limit) break
            }
        }
        return out
    }
}
