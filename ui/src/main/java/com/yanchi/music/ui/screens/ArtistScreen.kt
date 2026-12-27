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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.ArtistDetail
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.components.SongRow
import com.yanchi.music.ui.theme.Palette

/**
 * 音乐人页，版式对齐汽水（用户给的截图）：顶部大封面头图压暗、名字大字、
 * 名字下方一行「热门 N 首 · M 张专辑」+ 别名、可展开的简介，
 * 再接「播放全部 / 随机播放」两键、歌曲列表、专辑横向栅格。
 *
 * 数据全来自网易云真实接口（artist + artist/albums），没登录时会拉不到东西——
 * 这种情况直接显示接口的实话，不拿搜索结果拼一个假页。
 */
@Composable
fun ArtistScreen(
    detail: ArtistDetail?,
    loading: Boolean,
    currentKey: String?,
    favorites: Set<String>,
    onPlay: (Song) -> Unit,
    onPlayAll: () -> Unit,
    onShuffleAll: () -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onOpenAlbum: (String, String) -> Unit,
    onBack: () -> Unit,
) {
    var briefExpanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {

        if (loading && detail == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Palette.Amber, strokeWidth = 2.dp)
            }
        } else if (detail == null) {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("拉不到这个音乐人的资料", fontSize = 16.sp, color = MaterialTheme.colorScheme.onBackground)
                Spacer(Modifier.height(8.dp))
                Text(
                    // 这一页现在会按主力顺序问一圈，不再是「只有网易云能给」：
                    // 写死一句「登录网易云」会把「酷狗没开」「全网都在风控」都说成登录问题
                    "已按主力源顺序问过所有能给的源。可能是未登录、被风控，或这个 id 属于别的站——" +
                        "去「内容源」看一眼登录态和开关，具体原因在运行日志里",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 96.dp),
            ) {
                // 头图必须是列表的第一项，不能当固定背景层：
                // 固定层会原地不动，列表往上滚时内容压在图上、图片从行缝里透出来，
                // 标题还会在半透明的图上留一层残影（用户截图里就是这个）。
                item(key = "__head") {
                    Box(Modifier.fillMaxWidth().height(380.dp)) {
                        if (detail.coverUrl != null) {
                            AsyncImage(
                                model = detail.coverUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
                        }
                        // 压暗到底，名字才敢用白字；原来用 onBackground 的深色字压在图上，
                        // 深色对深色等于看不见
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Black.copy(alpha = 0.20f),
                                        Color.Black.copy(alpha = 0.55f),
                                        Color.Black.copy(alpha = 0.88f),
                                    ),
                                ),
                            ),
                        )
                        Column(
                            Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp)
                                .padding(bottom = 14.dp),
                        ) {
                            Text(
                                text = detail.name,
                                fontSize = 30.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "热门 ${detail.songCount} 首 · ${detail.albumCount} 张专辑",
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.72f),
                                )
                                if (detail.alias.isNotBlank()) {
                                    Text(
                                        text = " · ${detail.alias}",
                                        fontSize = 12.sp,
                                        color = Color.White.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (detail.brief.isNotBlank()) {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = detail.brief,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = Color.White.copy(alpha = 0.82f),
                                    maxLines = if (briefExpanded) 3 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable { briefExpanded = !briefExpanded },
                                )
                            }
                        }
                    }
                }

                item(key = "__actions") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(28.dp))
                                .background(Palette.Amber)
                                .clickable(enabled = detail.songs.isNotEmpty(), onClick = onPlayAll)
                                .padding(vertical = 13.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("播放全部 ${detail.songs.size}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                        Spacer(Modifier.width(10.dp))
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(28.dp))
                                .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f))
                                .clickable(enabled = detail.songs.isNotEmpty(), onClick = onShuffleAll)
                                .padding(vertical = 13.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Shuffle, null, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("随机播放", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                        }
                    }
                }

                item(key = "__songs_label") {
                    Text(
                        text = "歌曲",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(start = 20.dp, top = 6.dp, bottom = 8.dp),
                    )
                }

                items(detail.songs, key = { it.sourceId + ":" + it.id }) { song ->
                    SongRow(
                        song = song,
                        isCurrent = currentKey == song.sourceId + "|" + song.id,
                        isResolving = false,
                        onClick = { onPlay(song) },
                        sourceLabel = null,
                        isFavorite = (song.sourceId + "|" + song.id) in favorites,
                        onToggleFavorite = { onToggleFavorite(song) },
                        onPlayNext = { onPlayNext(song) },
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }

                if (detail.albums.isNotEmpty()) {
                    item(key = "__albums_label") {
                        Text(
                            text = "专辑",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp),
                        )
                    }
                    item(key = "__albums_row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(detail.albums, key = { "album_" + it.id }) { album ->
                                Column(
                                    modifier = Modifier
                                        .width(120.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        // 0.23.3：以前这里写死 "netease"。专辑卡来自音乐人页，
                                        // 但「哪个源」是数据里带的（AlbumHit.sourceId），界面不该替它决定
                                        .clickable { onOpenAlbum(album.id, album.sourceId) },
                                ) {
                                    AsyncImage(
                                        model = album.coverUrl,
                                        contentDescription = album.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .width(120.dp)
                                            .height(120.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        album.name,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onBackground,
                                    )
                                    Text(
                                        "${album.size} 首",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 返回键浮在头图上，滚动时也一直在
        IconButton(
            onClick = onBack,
            modifier = Modifier.statusBarsPadding().padding(start = 10.dp, top = 8.dp).size(38.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(Color.Black.copy(alpha = 0.38f)),
        ) {
            Icon(Icons.Rounded.ArrowBack, "返回", tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}
