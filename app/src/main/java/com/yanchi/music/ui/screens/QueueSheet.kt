package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.theme.PlayerPalette

/**
 * 播放队列面板：从播放页右下角那个「列表」图标进来，汽水是按一下就浮出这张卡片，
 * 而不是像以前那样直接把人退回音乐页。
 */
@Composable
fun QueueSheet(
    queue: List<Song>,
    index: Int,
    isPlaying: Boolean,
    onPlayIndex: (Int) -> Unit,
    onClose: () -> Unit,
    // 从播放页（固定深色）里打开就跟着深，从音乐页（跟随主题）里打开就跟着页面底色
    dark: Boolean = false,
) {
    val state = rememberLazyListState()
    val sheetBg = if (dark) PlayerPalette.Card else MaterialTheme.colorScheme.surface
    val txtMain = if (dark) PlayerPalette.TextPrimary else MaterialTheme.colorScheme.onSurface
    val txtSub = if (dark) PlayerPalette.TextSecondary else MaterialTheme.colorScheme.onSurfaceVariant
    val chipBg = if (dark) Color.White.copy(alpha = 0.08f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)

    // 打开时把当前这首滚到能看见的位置，不然 100 首的队列一进来停在第 1 首
    LaunchedEffect(index) {
        if (index in queue.indices) state.scrollToItem((index - 2).coerceAtLeast(0))
    }

    Box(Modifier.fillMaxSize()) {
        // 半透明遮罩，点击空白收面板
        Box(
            Modifier
                .fillMaxSize()
                .background(if (dark) Color.Black.copy(alpha = 0.55f) else Color(0xFF17130A).copy(alpha = 0.30f))
                .clickable { onClose() },
        )

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(560.dp)
                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .background(sheetBg)
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "播放队列",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtMain,
                    )
                    Text(
                        "${queue.size} 首 · 第 ${index + 1} 首",
                        fontSize = 11.sp,
                        color = txtSub,
                    )
                }
                Box(
                    Modifier.size(32.dp).clip(RoundedCornerShape(16.dp))
                        .background(chipBg)
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Close, null, Modifier.size(18.dp), tint = txtSub) }
            }

            LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(queue) { i, song ->
                    val active = i == index
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPlayIndex(i) }
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
                                .background(Brush.linearGradient(listOf(Color(0xFF23202C), Color(0xFF33293A)))),
                        ) {
                            val cover = song.coverUrl
                            if (!cover.isNullOrBlank()) {
                                AsyncImage(cover, null, Modifier.fillMaxSize())
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                song.title,
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) MaterialTheme.colorScheme.primary else txtMain,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                song.artist,
                                fontSize = 11.sp,
                                color = txtSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (active) {
                            Icon(
                                Icons.Rounded.GraphicEq,
                                null,
                                Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(18.dp)) }
            }
        }
    }
}
