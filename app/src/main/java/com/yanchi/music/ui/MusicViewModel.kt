package com.yanchi.music.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import com.yanchi.music.core.lyrics.LrcParser
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.source.bilibili.BilibiliSource
import com.yanchi.music.data.source.kuwo.KuwoSource
import com.yanchi.music.data.source.migu.MiguSource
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
)

class MusicViewModel(app: Application) : AndroidViewModel(app) {
    /** 顺序即优先级：网易云 > 酷我 > 咪咕 > B站 */
    private val sources: List<MusicSource> = listOf(
        NeteaseSource(),
        KuwoSource(),
        MiguSource(),
        BilibiliSource(),
    ).also { list -> list.forEach { SourceRegistry.register(it) } }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var ticker: Job? = null
    private var lyricJob: Job? = null

    private fun update(block: (UiState) -> UiState) {
        _state.value = block(_state.value)
    }

    fun setQuery(q: String) = update { it.copy(query = q) }

    fun search() {
        val q = _state.value.query.trim()
        if (q.isBlank()) return
        update { it.copy(loading = true, message = null) }
        viewModelScope.launch {
            val outcomes = runCatching {
                coroutineScope {
                    sources.map { src ->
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
                val srcId = sources[i].id
                val err = r.exceptionOrNull()
                if (err != null) {
                    android.util.Log.w("YanTing", "search $srcId 失败", err)
                } else {
                    android.util.Log.i("YanTing", "search $srcId -> ${r.getOrNull()?.size ?: 0} 条")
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
        val missing = list.filter { it.durationMs <= 0L }
        if (missing.isEmpty()) return
        viewModelScope.launch {
            missing.chunked(4).forEach { chunk ->
                chunk.map { song ->
                    async(Dispatchers.IO) {
                        val source = SourceRegistry.byId(song.sourceId) ?: return@async null
                        val ms = runCatching { source.enrichDuration(song) }.getOrNull()
                            ?: return@async null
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
            val raw = runCatching {
                SourceRegistry.byId(song.sourceId)?.lyric(song)
            }.getOrNull()
            val lines = withContext(Dispatchers.Default) { LrcParser.parse(raw) }
            update { it.copy(lyrics = lines, lyricsLoading = false) }
        }
    }

    /**
     * 先按曲目自己的源解析；拿不到再拿「歌名 + 歌手」去其它源搜同款。
     * 换源必须精确匹配歌名，绝不静默播成另一首歌。
     */
    private suspend fun resolveWithFallback(song: Song): Pair<Song, StreamInfo>? {
        val preferred = Quality.EXHIGH
        val primary = SourceRegistry.byId(song.sourceId)
        primary?.let { src ->
            runCatching { src.resolveStream(song, preferred) }.getOrNull()?.let { return song to it }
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
            val info = runCatching { src.resolveStream(match, preferred) }.getOrNull() ?: continue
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
        if (dur > 0) c.seekTo((dur * fraction).coerceIn(0f, 1f).toLong())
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
                    it.copy(
                        isPlaying = c.isPlaying,
                        positionMs = c.currentPosition.coerceAtLeast(0),
                        // 时长未知时保留曲目元数据里的时长，避免进度条与时间跳成 0:00
                        durationMs = if (dur > 0) dur else it.durationMs,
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
