package com.yanchi.music.ui.screens

import androidx.compose.runtime.Composable
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.UiState

/**
 * 专辑详情页。点搜索页里的专辑卡不再回搜索框重搜，而是整屏进这里，
 * 直接列出这张专辑的曲目；听书专辑是同一个版式，只是列表换成单集。
 */
@Composable
fun AlbumDetailScreen(
    state: UiState,
    onPlay: (Song) -> Unit,
    onPlayAll: () -> Unit,
    onShuffleAll: () -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onBack: () -> Unit,
) {
    val detail = state.albumDetail
    val sourceName = when (detail?.sourceId) {
        "ximalaya" -> "喜马拉雅"
        "netease" -> "网易云"
        "lizhi" -> "荔枝FM"
        else -> detail?.sourceId.orEmpty()
    }
    CollectionScreen(
        headerLabel = when (detail?.kind) {
            "audiobook" -> "听书专辑"
            "radio" -> "电台主播"
            else -> "专辑"
        },
        title = detail?.name.orEmpty(),
        subtitle = listOf(detail?.artist, sourceName)
            .filter { !it.isNullOrBlank() }
            .joinToString(" · "),
        coverUrl = detail?.coverUrl,
        description = detail?.takeIf { it.description.isNotBlank() }?.description,
        note = detail?.note?.takeIf { it.isNotBlank() },
        songs = detail?.songs.orEmpty(),
        currentKey = state.current?.let { it.sourceId + "|" + it.id },
        isFavorite = { (it.sourceId + "|" + it.id) in state.favorites },
        onPlay = onPlay,
        onPlayAll = onPlayAll,
        onShuffleAll = onShuffleAll,
        onToggleFavorite = onToggleFavorite,
        onBack = onBack,
        loading = state.albumLoading,
    )
}
