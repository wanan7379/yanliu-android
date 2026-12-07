package com.yanchi.music.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.lyrics.LrcParser
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.LocalLibrary
import com.yanchi.music.data.local.SearchHistory
import com.yanchi.music.data.source.local.LocalSource
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.audius.AudiusSource
import com.yanchi.music.data.source.bilibili.BilibiliSource
import com.yanchi.music.data.source.buguyy.BuguyySource
import com.yanchi.music.data.source.fangpi.FangpiSource
import com.yanchi.music.data.source.gequbao.GequbaoSource
import com.yanchi.music.data.source.yinyuedao.YinyuedaoSource
import com.yanchi.music.data.source.kuwo.KuwoSource
import com.yanchi.music.data.source.migu.MiguSource
import com.yanchi.music.data.source.mitu.MituSource
import com.yanchi.music.data.source.netease.NeteaseSource
import com.yanchi.music.player.PlayQueueState
import com.yanchi.music.player.PlayerHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiState(
    val query: String = "",
    val results: List<Song> = emptyList(),
    val loading: Boolean = false,
    val resolvingId: String? = null,
    val message: String? = null,
    val current: Song? = null,
    val currentQuality: Quality? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playerExpanded: Boolean = false,
    val queue: List<Song> = emptyList(),
    val queueIndex: Int = -1,
    val lyrics: List<LyricLine> = emptyList(),
    val lyricsLoading: Boolean = false,
    val favorites: Set<String> = emptySet(),
    val localSongs: List<Song> = emptyList(),
    val localLoading: Boolean = false,
    val localPermission: Boolean = false,
)

class MusicViewModel(app: Application) : AndroidViewModel(app) {
    /** 顺序即优先级：网易云 > 酷我 > 咪咕 > QQMP3 > buguyy > B站 > Audius */
    private val sources: List<MusicSource> = listOf(
        NeteaseSource(),
        KuwoSource(),
        MiguSource(),
        MituSource(),
        BuguyySource(),
        GequbaoSource(),
        FangpiSource(),
        YinyuedaoSource(),
        BilibiliSource(),
        AudiusSource(),
    ).also { list ->
        list.forEach { SourceRegistry.register(it) }
        // 本地源只用于解析本地曲目，不参与在线跨源搜索
        SourceRegistry.register(LocalSource())
    }

    private val _state = MutableStateFlow(UiState(favorites = Favorites.all()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var ticker: Job? = null
    private var lyricJob: Job? = null

    private fun update(block: (UiState) -> UiState) {
        _state.value = block(_state.value)
    }

    fun setQuery(q: String) = update { it.copy(query = q) }

    /** 心形按钮：本机收藏，立即反映到列表 */
    fun toggleFavorite(song: Song): Boolean {
        val now = Favorites.toggle(song)
        update { it.copy(favorites = Favorites.all()) }
        YLog.i("favorite", "${if (now) "收藏" else "取消收藏"} ${song.title} (${song.sourceId}/${song.id})")
        return now
    }

    fun search() {
        val q = _state.value.query.trim()
        if (q.isBlank()) return
        SearchHistory.add(q)
        update { it.copy(loading = true, message = null) }
        viewModelScope.launch {
            // 音源中心里被关掉的源不参与搜索
            val active = sources.filter { SourceToggle.isEnabled(it.id) }
            val outcomes = runCatching {
                coroutineScope {
                    active.map { src ->
                        async(Dispatchers.IO) {
                            runCatching {
                                src.search(q, size = if (src.id == "netease") 20 else 12)
                            }
                        }
                    }.awaitAll()
                }
            }.getOrNull().orEmpty()

            // 异常不能被吞掉：区分「请求失败」与「确实没搜到」，也把原因写进日志
            outcomes.forEachIndexed { i, r ->
                val srcId = active[i].id
                val err = r.exceptionOrNull()
                val n = r.getOrNull()?.size ?: 0
                if (err != null) {
                    YLog.w("search", "$srcId 请求失败: $q", err)
                } else if (n == 0) {
                    YLog.w("search", "$srcId 无结果: $q")
                } else {
                    YLog.i("search", "$srcId -> $n 条: $q")
                }
            }
            val anySuccess = outcomes.any { it.isSuccess }
            val merged = outcomes.mapNotNull { it.getOrNull() }.flatten()
                // 同名同歌手只留前一个，保持网易云优先
                .distinctBy { it.title.trim() + "|" + it.artist.trim() }

            update {
                it.copy(
                    results = merged,
                    loading = false,
                    message = when {
                        merged.isNotEmpty() -> null
                        !anySuccess -> "所有源都请求失败了（网络或接口异常）"
                        else -> "没有搜到结果"
                    },
                )
            }
            fillMissingDurations(merged)
        }
    }

    /**
     * 咪咕的列表接口不带时长，只能一首一首查详情。这里丢到后台按 4 条并发补，
     * 补到一条刷一条，列表先出来、时长随后填上，不阻塞搜索。
     */
    private fun fillMissingDurations(list: List<Song>) {
        // 按源配额补：mitu/buguyy 要现解析才能反推时长，全量补会把搜索后的网络占满
        val missing = list.filter { it.durationMs <= 0L }
            .groupBy { it.sourceId }
            .flatMap { (_, songs) -> songs.take(12) }
        if (missing.isEmpty()) return
        viewModelScope.launch {
            missing.chunked(4).forEach { chunk ->
                chunk.map { song ->
                    async(Dispatchers.IO) {
                        val source = SourceRegistry.byId(song.sourceId) ?: return@async null
                        val result = runCatching { source.enrichDuration(song) }
                        val dur = result.getOrNull()
                        if (result.isFailure) {
                            YLog.w("duration", "${song.sourceId}/${song.extra} 补时长失败", result.exceptionOrNull())
                        } else {
                            YLog.i("duration", "${song.sourceId}/${song.extra} -> $dur")
                        }
                        val ms = result.getOrNull() ?: return@async null
                        Triple(song.sourceId, song.id, ms)
                    }
                }.awaitAll().filterNotNull().forEach { (sourceId, id, ms) ->
                    update { st ->
                        st.copy(
                            results = st.results.map {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                            queue = st.queue.map {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                            current = st.current?.let {
                                if (it.sourceId == sourceId && it.id == id && it.durationMs <= 0L)
                                    it.copy(durationMs = ms) else it
                            },
                        )
                    }
                }
            }
        }
    }

    /** 搜索结果即播放队列，点哪首从哪首开始，上一首/下一首在队列内走 */
    fun play(song: Song) {
        val list = _state.value.results.takeIf { it.isNotEmpty() } ?: listOf(song)
        val idx = list.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: 0
        load(list, idx)
    }

    /** 「下一首」按钮：插到当前曲目后面，不打断正在放的这首 */
    fun enqueueNext(song: Song) {
        val s = _state.value
        if (s.queue.isEmpty()) {
            load(listOf(song), 0)
            return
        }
        val at = (s.queueIndex + 1).coerceIn(0, s.queue.size)
        val newQueue = s.queue.toMutableList().also { it.add(at, song) }
        update { it.copy(queue = newQueue) }
        PlayQueueState.update(newQueue, s.queueIndex, next = { next() }, prev = { prev() })
        YLog.i("queue", "插入下一首「${song.title}」@ $at")
    }

    /** 扫一遍本机音频库，写进 state 供本地音乐页展示 */
    fun refreshLocal() {
        if (_state.value.localLoading) return
        val ctx = getApplication<Application>()
        update { it.copy(localLoading = true) }
        viewModelScope.launch {
            if (!LocalLibrary.hasPermission(ctx)) {
                YLog.w("local", "没有读取音频权限，跳过扫描")
                update { it.copy(localLoading = false, localPermission = false) }
                return@launch
            }
            val songs = runCatching { LocalLibrary.scan(ctx) }.getOrElse {
                YLog.e("local", "本地扫描异常", it)
                emptyList()
            }
            update {
                it.copy(localSongs = songs, localLoading = false, localPermission = true)
            }
        }
    }

    /** 本地列表点第 index 首，队列就是整个本地列表 */
    fun playLocalAt(index: Int) {
        val list = _state.value.localSongs
        if (index in list.indices) load(list, index)
    }

    /** 从系统「打开音频」进来的单个文件 */
    fun playLocalUri(uri: Uri) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val song = LocalLibrary.songFromUri(ctx, uri) ?: run {
                update { it.copy(message = "这个文件读不出来") }
                return@launch
            }
            update { it.copy(localPermission = LocalLibrary.hasPermission(ctx)) }
            load(listOf(song), 0)
        }
    }

    fun next() {
        val s = _state.value
        if (s.queueIndex + 1 < s.queue.size) load(s.queue, s.queueIndex + 1)
    }

    /** 从队列里直接点某一首（音乐页的播放列表用） */
    fun playInQueue(index: Int) {
        val s = _state.value
        if (index in s.queue.indices) load(s.queue, index)
    }

    fun prev() {
        val s = _state.value
        if (s.queueIndex - 1 >= 0) load(s.queue, s.queueIndex - 1)
    }

    private fun load(queue: List<Song>, index: Int) {
        val song = queue.getOrNull(index) ?: return
        update {
            it.copy(
                resolvingId = song.id,
                message = null,
                queue = queue,
                queueIndex = index,
            )
        }
        // 同步给 MediaSession 一侧，通知卡才会出现「下一首」，点它走这里的解析链路
        PlayQueueState.update(queue, index, next = { next() }, prev = { prev() })
        viewModelScope.launch {
            val resolved = resolveWithFallback(song)
            if (resolved == null) {
                update {
                    it.copy(
                        resolvingId = null,
                        message = "《${song.title}》在所有源都不可用",
                    )
                }
                return@launch
            }
            val (matched, info) = resolved
            val ctx = getApplication<Application>()
            val c = withContext(Dispatchers.Main) { PlayerHolder.controller(ctx) }
            controller = c
            PlayerHolder.play(c, info.url, matched.title, matched.artist, matched.coverUrl, info.headers)
            update {
                it.copy(
                    current = matched,
                    currentQuality = info.quality,
                    resolvingId = null,
                    isPlaying = true,
                    positionMs = 0,
                    durationMs = matched.durationMs,
                    message = if (matched.sourceId != song.sourceId) {
                        "已切到${SourceRegistry.byId(matched.sourceId)?.displayName ?: matched.sourceId}播放"
                    } else null,
                )
            }
            startTicker()
            loadLyrics(matched)
        }
    }

    /**
     * 歌词只对当前曲目取，且跟随曲目切换重新拉。拿不到就留空，界面自动隐藏歌词入口。
     * 目前网易云、咪咕有歌词实现，酷我返回 null。
     */
    private fun loadLyrics(song: Song) {
        lyricJob?.cancel()
        update { it.copy(lyrics = emptyList(), lyricsLoading = true) }
        lyricJob = viewModelScope.launch {
            val raw = fetchLyricWithFallback(song)
            val lines = withContext(Dispatchers.Default) { LrcParser.parse(raw) }
            if (raw.isNullOrBlank()) {
                YLog.w("lyric", "${song.sourceId}/${song.id} 没有拿到歌词")
            } else if (lines.isEmpty()) {
                YLog.w("lyric", "${song.sourceId}/${song.id} 拿到 ${raw.length} 字符但解析不出时间戳")
            } else {
                YLog.i("lyric", "${song.sourceId}/${song.id} -> ${raw.length} 字符, ${lines.size} 行")
            }
            update { it.copy(lyrics = lines, lyricsLoading = false) }
        }
    }

    /**
     * 歌词：先问曲目自己的源；它没有（酷我、B站、Audius 都不给）就拿「歌名 + 歌手」
     * 去别的源找同名曲借歌词——这才是「酷我播的歌也有歌词」的关键。
     */
    private suspend fun fetchLyricWithFallback(song: Song): String? {
        SourceRegistry.byId(song.sourceId)?.let { src ->
            val own = runCatching { src.lyric(song) }.getOrNull()
            if (!own.isNullOrBlank() && own.contains("[0")) {
                YLog.i("lyric", "${src.id} 本源歌词命中: ${song.title}")
                return own
            }
        }
        for (src in sources.filter { it.id != song.sourceId }) {
            val candidates = runCatching {
                src.search("${song.title} ${song.artist}".trim(), size = 3)
            }.getOrDefault(emptyList())
            val match = candidates.firstOrNull {
                val t = it.title.trim()
                t == song.title.trim() || t.startsWith(song.title.trim())
            } ?: continue
            val lrc = runCatching { src.lyric(match) }.getOrNull()
            if (!lrc.isNullOrBlank() && lrc.contains("[0")) {
                YLog.i("lyric", "跨源借歌词 ${src.id}: ${match.title} / ${match.artist}")
                return lrc
            }
        }
        return null
    }

    /**
     * 先按曲目自己的源解析；拿不到再拿「歌名 + 歌手」去其它源搜同款。
     * 换源必须精确匹配歌名，绝不静默播成另一首歌。
     */
    private suspend fun resolveWithFallback(song: Song): Pair<Song, StreamInfo>? {
        val preferred = Quality.EXHIGH
        val primary = SourceRegistry.byId(song.sourceId)
        primary?.let { src ->
            val r = runCatching { src.resolveStream(song, preferred) }
            r.getOrNull()?.let {
                YLog.i("stream", "${src.id} 本源直链 OK: ${it.url.take(80)}")
                return song to it
            }
            YLog.w("stream", "${src.id} 本源取流失败，转跨源: ${song.title}", r.exceptionOrNull())
        }
        for (src in sources.filter { it.id != song.sourceId }) {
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
                continue
            }
            YLog.i("stream", "跨源命中 ${src.id}: ${match.title} / ${match.artist}")
            return match to info
        }
        return null
    }

    fun togglePlay() {
        val c = controller ?: return
        // 播到结尾后再点播放，必须先回开头，否则播放器停在 ENDED 上不会有任何反应
        if (c.playbackState == androidx.media3.common.Player.STATE_ENDED) {
            c.seekTo(0)
            c.play()
            return
        }
        if (c.isPlaying) c.pause() else c.play()
    }

    fun seekTo(fraction: Float) {
        val c = controller ?: return
        val dur = c.duration.takeIf { it > 0 } ?: _state.value.durationMs
        if (dur > 0) {
            // 这里以前写成 coerceIn(0f, 1f)：毫秒值被当成 fraction 截成 1ms，
            // 于是任何拖动都表现成「从头开始播」—— 就是那个进度条归零的 bug
            val target = (dur.toDouble() * fraction).toLong().coerceIn(0L, dur)
            YLog.i("player", "seek -> ${target}ms (fraction=${"%.3f".format(fraction)}) c.dur=${c.duration} stateDur=${_state.value.durationMs} songDur=${_state.value.current?.durationMs}")
            c.seekTo(target)
        }
    }

    fun expandPlayer(expanded: Boolean) = update { it.copy(playerExpanded = expanded) }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (true) {
                val c = controller ?: break
                // 每首歌都是独立的 MediaItem，播放器自己不会跨曲目走，播完必须由这里推进队列
                if (c.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    val s = _state.value
                    if (s.queueIndex + 1 < s.queue.size) {
                        viewModelScope.launch { next() }
                    } else {
                        update { it.copy(isPlaying = false, positionMs = it.durationMs) }
                    }
                    break
                }
                val dur = c.duration
                update {
                    val cur = it.current
                    val needPatch = dur > 0 && cur != null && cur.durationMs <= 0
                    val patched = if (needPatch) cur!!.copy(durationMs = dur) else cur
                    it.copy(
                        isPlaying = c.isPlaying,
                        positionMs = c.currentPosition.coerceAtLeast(0),
                        // 时长未知时保留曲目元数据里的时长，避免进度条与时间跳成 0:00
                        durationMs = if (dur > 0) dur else it.durationMs,
                        current = patched,
                        // 播放器一拿到真实时长就回写到列表/队列，列表里的 --:-- 跟着消失
                        results = if (needPatch) it.results.map { s ->
                            if (s.sourceId == cur!!.sourceId && s.id == cur.id) s.copy(durationMs = dur) else s
                        } else it.results,
                        queue = if (needPatch) it.queue.map { s ->
                            if (s.sourceId == cur!!.sourceId && s.id == cur.id) s.copy(durationMs = dur) else s
                        } else it.queue,
                    )
                }
                delay(500)
            }
        }
    }

    override fun onCleared() {
        ticker?.cancel()
        lyricJob?.cancel()
        super.onCleared()
    }
}
