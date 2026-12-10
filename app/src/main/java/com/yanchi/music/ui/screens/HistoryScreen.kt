package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.local.PlayHistory
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.components.SongRow
import com.yanchi.music.ui.theme.Palette

/**
 * 「历史」页：不再是单纯一条「最近播放」。
 *
 * 分五栏：全部 / 歌曲 / 视频 / 有声书 / 电台。
 * 歌曲、有声书、电台来自 PlayHistory（记录时就带了类型），
 * 视频来自 MvHistory（视频不走播放器，另存一份）。
 */
private val HISTORY_TABS = listOf(
    "全部" to "",
    "歌曲" to "song",
    "视频" to "video",
    "有声书" to "audiobook",
    "电台" to "radio",
)

@Composable
fun HistoryScreen(
    entries: List<PlayHistory.Entry>,
    mvs: List<MvItem>,
    currentKey: String?,
    isFavorite: (Song) -> Boolean,
    onPlay: (Song) -> Unit,
    onPlayFrom: (List<Song>, Song) -> Unit,
    onOpenMv: (MvItem) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
) {
    var tab by remember { mutableStateOf("") }

    val songs = remember(entries, tab) {
        if (tab.isBlank() || tab == "video") emptyList()
        else entries.filter { tab == "" || it.kind == tab }.map { it.song }
    }
    val videoList = remember(mvs, tab) {
        if (tab == "song" || tab == "audiobook" || tab == "radio") emptyList() else mvs
    }

    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.width(14.dp))
            Text(
                "历史",
                fontSize = 26.sp,
                fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            if (entries.isNotEmpty() || mvs.isNotEmpty()) {
                Box(
                    Modifier.size(38.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onClear() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.DeleteSweep, "清空历史", Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(HISTORY_TABS) { (label, key) ->
                val on = key == tab
                Box(
                    Modifier.height(30.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(
                            if (on) Palette.Amber.copy(alpha = 0.9f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                        )
                        .clickable { tab = key }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        fontSize = 12.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        color = if (on) androidx.compose.ui.graphics.Color.White
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (songs.isEmpty() && videoList.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (tab.isBlank()) "还没有播放记录" else "这一栏还没有记录",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // 视频走一条竖版的卡：16:9 缩略 + 时长 + 作者
            if (videoList.isNotEmpty() && (tab.isBlank() || tab == "video")) {
                items(videoList, key = { "mv:" + it.sourceId + it.id }) { mv ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenMv(mv) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.width(126.dp).height(72.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            AsyncImage(
                                model = mv.coverUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                Modifier.align(Alignment.BottomEnd).padding(4.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f))
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    "%d:%02d".format((mv.durationMs / 1000 / 60).toInt(), (mv.durationMs / 1000 % 60).toInt()),
                                    fontSize = 9.sp,
                                    color = androidx.compose.ui.graphics.Color.White,
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                mv.title,
                                fontSize = 14.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "视频 · ${mv.author}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp), tint = Palette.Amber)
                    }
                }
            }

            if (songs.isNotEmpty()) {
                itemsIndexed(songs, key = { _, song -> "s:" + song.sourceId + song.id + song.title }) { _, song ->
                    SongRow(
                        song = song,
                        isCurrent = currentKey == song.sourceId + "|" + song.id,
                        isResolving = false,
                        isFavorite = isFavorite(song),
                        onClick = { onPlayFrom(songs, song) },
                    )
                }
            }
        }
    }
}
