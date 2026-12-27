package com.yanchi.music.ui.text

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.data.social.EmoteGroup
import com.yanchi.music.ui.theme.Palette

/**
 * 选表情面板：一包一页，点一个往输入框插 `[码]`。
 *
 * 为什么和 [EmoteText] 共用同一个码表：渲染是「码 → 图」，插入是「图 → 码」，两边必须
 * 认同一份数据，否则插进去的码在列表里画不出来。所以这里只收 [urls]（已按平台合并过
 * 本地文件优先的那张表），不自己拼 URL。
 *
 * 为什么按包分页：B 站一个 business 下挂七八套包（默认小黄脸、颜文字、各活动包），
 * 拍平铺一屏没法用；旧缓存只有拍平表时上层会给单组「全部」兜底。
 *
 * [tip] 非空表示没登录/没取到 —— 面板不画空网格，直接把这句说清楚（B 站表情包必须登录）。
 */
@Composable
fun EmotePicker(
    groups: List<EmoteGroup>,
    urls: Map<String, String>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    tip: String? = null,
) {
    val usable = remember(groups, urls) { groups.filter { g -> g.codes.any { urls.containsKey(it) } } }
    var tab by remember(groups) { mutableStateOf(0) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("表情", color = Color(0xFF9AA0A6), fontSize = 11.sp)
            Spacer(Modifier.width(8.dp))
            Text("点一个插到光标处", color = Color(0xFF5E6166), fontSize = 10.sp)
        }
        if (usable.isEmpty()) {
            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                Text(
                    tip ?: "表情还没取到（登录后重进评论面板会重试）",
                    color = Color(0xFF7E8187),
                    fontSize = 12.sp,
                )
            }
            return@Column
        }
        if (usable.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(usable.size) { i ->
                    val on = i == tab
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (on) Palette.Amber else Color(0xFF26262C))
                            .clickable { tab = i }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            usable[i].name,
                            color = if (on) Color(0xFF101014) else Color(0xFFC9CCD1),
                            fontSize = 11.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        val codes = usable.getOrNull(tab)?.codes.orEmpty()
        LazyVerticalGrid(
            columns = GridCells.Fixed(7),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.fillMaxWidth().height(168.dp),
        ) {
            items(codes) { code ->
                val url = urls[code] ?: return@items
                Box(
                    Modifier.size(48.dp).clickable { onPick(code) },
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(
                        model = url,
                        contentDescription = code,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
        }
    }
}
