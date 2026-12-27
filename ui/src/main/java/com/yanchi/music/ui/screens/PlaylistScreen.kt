package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.components.SongRow
import com.yanchi.music.ui.theme.Palette

/**
 * 歌单页：从「我的」点「我喜欢的音乐 / 最近播放」进来的列表。
 * 以前这两张卡直接跳发现页（占位实现），现在真给一份列表，点了就能播。
 */
@Composable
fun PlaylistScreen(
    title: String,
    songs: List<Song>,
    currentKey: String?,
    isFavorite: (Song) -> Boolean,
    onPlay: (Song) -> Unit,
    onPlayAll: (List<Song>) -> Unit,
    onShuffleAll: (List<Song>) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onBack: () -> Unit,
    /** 从歌单里点一首歌，队列要按整张歌单铺，不能只放这一首 */
    onPlayFrom: ((List<Song>, Song) -> Unit)? = null,
) {
    // 歌单页与专辑页共用同一套汽水式版式，这里只喂数据
    CollectionScreen(
        headerLabel = "歌单",
        title = title,
        subtitle = "砚流",
        coverUrl = songs.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl,
        description = null,
        note = null,
        songs = songs,
        currentKey = currentKey,
        isFavorite = isFavorite,
        onPlay = onPlay,
        onPlayAll = { onPlayAll(songs) },
        onShuffleAll = { onShuffleAll(songs) },
        onToggleFavorite = onToggleFavorite,
        onBack = onBack,
        emptyText = "这个歌单还是空的 · 去发现页或搜索里收藏几首",
        onPlayFrom = onPlayFrom,
    )
}
