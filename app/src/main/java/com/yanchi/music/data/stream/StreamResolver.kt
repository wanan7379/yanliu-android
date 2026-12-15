package com.yanchi.music.data.stream

import com.yanchi.music.core.auth.AuthHeaders
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.auth.LoginSpecs
import com.yanchi.music.data.model.ResolveFailReason
import com.yanchi.music.data.model.ResolveFailure
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry

/**
 * 取流编排：本源直链 → 换源指定源 → 跨源同款，全部带缓存与失败分层。
 *
 * 从 `MusicViewModel` 里搬出来的第一刀（0.13.97）。原来这段和 70 个 UI 字段搅在一起，
 * 想改「跨源上限」「缓存时长」都要在 2000 行里翻。现在它只管一件事：
 * 给一首歌找一个能播的直链，并如实说清每个源为什么没成。
 *
 * 依赖四件事，都由外部注入，Resolver 自己不持有 UI 状态：
 * - `sourcesProvider`：当前启用的源列表（顺序即优先级）
 * - `qualityProvider`：当前选的音质
 * - `forcedFirstProvider` / `clearForcedFirst`：用户点「换个源」时指定先试哪个
 */
class StreamResolver(
    private val sourcesProvider: () -> List<MusicSource>,
    private val qualityProvider: () -> Quality,
    private val forcedFirstProvider: () -> String?,
    private val clearForcedFirst: () -> Unit,
) {

    /** 跨源最多试几个：每多试一个源 = 一次 search + 一次 resolve，全走完就是风控最敏感的模式 */
    private val CROSS_SOURCE_LIMIT = 6

    private class StreamHit(val pair: Pair<Song, StreamInfo>, val at: Long)

    private val streamCache = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, StreamHit>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StreamHit>?) = size > 24
        }
    )
    private val STREAM_CACHE_TTL_MS = 8 * 60 * 1000L

    private fun cacheKey(song: Song, quality: Quality) = "${song.sourceId}:${song.id}:${quality.name}"

    private fun cacheGet(key: String): Pair<Song, StreamInfo>? {
        val hit = streamCache[key] ?: return null
        if (System.currentTimeMillis() - hit.at > STREAM_CACHE_TTL_MS) {
            streamCache.remove(key)
            return null
        }
        return hit.pair
    }

    private fun cachePut(key: String, pair: Pair<Song, StreamInfo>) {
        streamCache[key] = StreamHit(pair, System.currentTimeMillis())
    }

    /**
     * 一条曲子的取流：先本源，再跨源。
     *
     * 返回值后半段是**每个源为什么没成**——这决定了失败时界面该说「需要登录」还是「网络不通」。
     * 没有这段信息，用户只能看到「在所有源都不可用」，然后不知道下一步该干什么。
     */
    suspend fun resolve(song: Song): Pair<Pair<Song, StreamInfo>?, List<ResolveFailure>> {
        val preferred = qualityProvider()
        val failures = mutableListOf<ResolveFailure>()
        val cacheKey = cacheKey(song, preferred)
        if (forcedFirstProvider() == null) {
            cacheGet(cacheKey)?.let {
                YLog.i("stream", "取流缓存命中 ${it.first.sourceId}: ${song.title}")
                return it to failures
            }
        }
        // 「换个源」：这次先拿用户点的那个源去搜同款，成了就用它，不成就继续按原顺序全走一遍
        forcedFirstProvider()?.let { fid ->
            clearForcedFirst()
            val src = SourceRegistry.byId(fid)
            if (src != null && src.id != song.sourceId) {
                val candidates = runCatching {
                    src.search("${song.title} ${song.artist}".trim(), size = 5)
                }.getOrDefault(emptyList())
                val match = candidates.firstOrNull { it.title.trim() == song.title.trim() }
                    ?: candidates.firstOrNull {
                        song.title.length >= 2 && it.title.contains(song.title.take(4))
                    }
                if (match != null) {
                    val r = runCatching { src.resolveStream(match, preferred) }
                    val info = r.getOrNull()
                    if (info != null) {
                        YLog.i("stream", "换源命中 ${src.id}: ${match.title} / ${match.artist}")
                        cachePut(cacheKey, match to info)
                        return (match to info) to failures
                    }
                    YLog.w("stream", "换源 ${src.id} 还是拿不到: ${match.title}", r.exceptionOrNull())
                    failures += ResolveFailure(src.id, src.displayName, classifyFailure(src.id, r.exceptionOrNull()))
                } else {
                    YLog.i("stream", "换源 ${src.id} 没搜到同款: ${song.title}")
                    failures += ResolveFailure(src.id, src.displayName, ResolveFailReason.EMPTY)
                }
            }
        }
        val primary = SourceRegistry.byId(song.sourceId)
        primary?.let { src ->
            val r = runCatching { src.resolveStream(song, preferred) }
            r.getOrNull()?.let {
                YLog.i("stream", "${src.id} 本源直链 OK: ${it.url.take(80)}")
                cachePut(cacheKey, song to it)
                return (song to it) to failures
            }
            YLog.w("stream", "${src.id} 本源取流失败，转跨源: ${song.title}", r.exceptionOrNull())
            failures += ResolveFailure(src.id, src.displayName, classifyFailure(src.id, r.exceptionOrNull()))
        }
        // 跨源不是越多越好：每多试一个源，就是往那个站点多打一次 search + 一次 resolve。
        // 一轮把所有源都走完（26 个 × 2 次请求），恰好是站点风控最敏感的模式；
        // 这里收紧到最多 CROSS_SOURCE_LIMIT 个，并且这轮已经失败过的源不重复试。
        val alreadyFailed = failures.map { it.sourceId }.toSet()
        var crossTried = 0
        for (src in sourcesProvider().filter { it.id != song.sourceId && it.id !in alreadyFailed }) {
            if (crossTried >= CROSS_SOURCE_LIMIT) {
                YLog.i("stream", "跨源已试 ${CROSS_SOURCE_LIMIT} 个源，剩下的这轮不再打扰: ${song.title}")
                break
            }
            crossTried++
            val candidates = runCatching {
                src.search("${song.title} ${song.artist}".trim(), size = 5)
            }.getOrDefault(emptyList())
            val match = candidates.firstOrNull { it.title.trim() == song.title.trim() }
                ?: candidates.firstOrNull {
                    song.title.length >= 2 && it.title.contains(song.title.take(4))
                }
                ?: continue
            val r = runCatching { src.resolveStream(match, preferred) }
            val info = r.getOrNull()
            if (info == null) {
                YLog.w("stream", "跨源 ${src.id} 也取不到: ${match.title}", r.exceptionOrNull())
                failures += ResolveFailure(src.id, src.displayName, classifyFailure(src.id, r.exceptionOrNull()))
                continue
            }
            YLog.i("stream", "跨源命中 ${src.id}: ${match.title} / ${match.artist}")
            cachePut(cacheKey, match to info)
            return (match to info) to failures
        }
        return null to failures
    }

    /**
     * 判断一个源为什么没取到流。
     *
     * 顺序很重要：先看异常类型（能确定是网络问题就别怪账号），再判断登录态，
     * 最后才落到「登录了还给不出 = 需要会员」。全部是近似判断，所以只在提示文案里用，
     * 不参与「这首歌到底能不能播」的结论——那个结论只认真正拿到的直链。
     */
    fun classifyFailure(sourceId: String, err: Throwable?): ResolveFailReason {
        val rootCause = generateSequence(err) { it.cause }.lastOrNull() ?: err
        if (rootCause is java.net.SocketTimeoutException) return ResolveFailReason.TIMEOUT
        if (rootCause is java.net.UnknownHostException) return ResolveFailReason.NETWORK
        if (rootCause is java.net.ConnectException) return ResolveFailReason.NETWORK
        val message = (rootCause?.message ?: err?.message ?: "").lowercase()
        // 源自己明确的「要账号」信号，比猜登录态准
        if (message.contains("need-login")) return ResolveFailReason.NEED_LOGIN
        if (message.contains("502") || message.contains("503") || message.contains("connection reset") ||
            message.contains("failed to connect") || message.contains("timeout")
        ) return if (message.contains("timeout")) ResolveFailReason.TIMEOUT else ResolveFailReason.NETWORK

        val spec = LoginSpecs.byId(sourceId)
        if (spec != null) {
            val logged = spec.requiredKeys.any { AuthHeaders.contains(spec.cookieHost, it) }
            if (!logged) return ResolveFailReason.NEED_LOGIN
            return ResolveFailReason.NEED_VIP
        }
        return if (err == null) ResolveFailReason.EMPTY else ResolveFailReason.UNKNOWN
    }

}
