package com.yanchi.music.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.data.source.netease.NeteaseSource
import com.yanchi.music.player.PlayerHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
)

class MusicViewModel(app: Application) : AndroidViewModel(app) {
    private val source = NeteaseSource().also { SourceRegistry.register(it) }
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var ticker: Job? = null

    private fun update(block: (UiState) -> UiState) {
        _state.value = block(_state.value)
    }

    fun setQuery(q: String) = update { it.copy(query = q) }

    fun search() {
        val q = _state.value.query.trim()
        if (q.isBlank()) return
        update { it.copy(loading = true, message = null) }
        viewModelScope.launch {
            val result = runCatching { source.search(q, size = 30) }
            result.fold(
                onSuccess = { list ->
                    update {
                        it.copy(
                            results = list,
                            loading = false,
                            message = if (list.isEmpty()) "没有搜到结果" else null,
                        )
                    }
                },
                onFailure = { e ->
                    update { it.copy(loading = false, message = "搜索失败：${e.message ?: e.javaClass.simpleName}") }
                },
            )
        }
    }

    fun play(song: Song) {
        update { it.copy(resolvingId = song.id, message = null) }
        viewModelScope.launch {
            val info = runCatching { source.resolveStream(song) }.getOrNull()
            if (info == null) {
                update { it.copy(resolvingId = null, message = "该曲目暂不可用（版权或需要登录凭证）") }
                return@launch
            }
            val ctx = getApplication<Application>()
            val c = withContext(Dispatchers.Main) { PlayerHolder.controller(ctx) }
            controller = c
            PlayerHolder.play(c, info.url, song.title, song.artist, song.coverUrl)
            update {
                it.copy(
                    current = song,
                    currentQuality = info.quality,
                    resolvingId = null,
                    isPlaying = true,
                    positionMs = 0,
                    durationMs = song.durationMs,
                )
            }
            startTicker()
        }
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    fun seekTo(fraction: Float) {
        val c = controller ?: return
        val dur = c.duration
        if (dur > 0) c.seekTo((dur * fraction).toLong())
    }

    fun expandPlayer(expanded: Boolean) = update { it.copy(playerExpanded = expanded) }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (true) {
                val c = controller ?: break
                update {
                    it.copy(
                        isPlaying = c.isPlaying,
                        positionMs = c.currentPosition.coerceAtLeast(0),
                        durationMs = c.duration.coerceAtLeast(0),
                    )
                }
                delay(500)
            }
        }
    }

    override fun onCleared() {
        ticker?.cancel()
        super.onCleared()
    }
}
