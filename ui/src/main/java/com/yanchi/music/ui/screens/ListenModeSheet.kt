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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.theme.Palette

/**
 * 汽水「模式选择」页那张网格。
 *
 * 名字是照汽水截图一格一格读下来的（2026-12-11 用户提供的长截图），
 * 不是自己编的风格标签；「音乐视频 / 超清全景声 / 会员专区」那三格在汽水里是入口不是歌单，
 * 这里不混进来。点一格 = 按这个标签去搜歌、整队换掉、从第一首开播。
 */
data class ListenMode(val name: String, val emoji: String)

object ListenModes {
    val all: List<ListenMode> = listOf(
        ListenMode("DJ模式", "🎧"),
        ListenMode("治愈", "🫧"),
        ListenMode("轻音乐", "🎵"),
        ListenMode("雨天", "☔️"),
        ListenMode("深夜EMO", "🌧"),
        ListenMode("助眠模式", "🌙"),
        ListenMode("动感健身", "🏃"),
        ListenMode("抖音漫游", "🎶"),
        ListenMode("洗澡", "🛁"),
        ListenMode("Chill放松", "🍃"),
        ListenMode("快乐时光", "😊"),
        ListenMode("电音", "🔊"),
        ListenMode("好运", "🍀"),
        ListenMode("图书馆", "🏛"),
        ListenMode("粤语", "🀄️"),
        ListenMode("通勤必听", "🚌"),
        ListenMode("失恋必听", "💔"),
        ListenMode("躺平", "🛋"),
        ListenMode("欧美", "En"),
        ListenMode("打扫", "🧹"),
        ListenMode("国风", "🏮"),
        ListenMode("打游戏", "🎮"),
        ListenMode("驾车", "🚗"),
        ListenMode("专注模式", "📖"),
        ListenMode("说唱", "🎤"),
        ListenMode("沉浸0.8x", "🌊"),
        ListenMode("夜晚", "🌜"),
        ListenMode("小酒馆", "🍸"),
        ListenMode("KTV必点", "🎙"),
        ListenMode("起床", "🌅"),
        ListenMode("浪漫情歌", "💗"),
        ListenMode("摇滚", "🤘"),
        ListenMode("R&B", "🎷"),
        ListenMode("佛系时间", "🧘"),
        ListenMode("怀旧老歌", "📻"),
        ListenMode("民谣", "🪕"),
        ListenMode("甜美女声", "👩‍🎤"),
        ListenMode("K-pop", "한"),
        ListenMode("日语", "あ"),
        ListenMode("旅行", "🧳"),
        ListenMode("摸鱼", "🐟"),
        ListenMode("儿歌", "🐴"),
        ListenMode("海边", "🏝"),
        ListenMode("乡村", "🏡"),
        ListenMode("古典", "🏛"),
    )
}

/** 全屏模式网格：3 列，暗底，点一格直接开播 */
@Composable
fun ListenModeSheet(
    onPick: (ListenMode) -> Unit,
    onClose: () -> Unit,
    loadingMode: String? = null,
) {
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.yanchi.music.core.log.YLog.i("ui", "听歌模式面板已渲染")
    }
    // 面板进场：淡入 + 从 92% 慢慢放大到 100%，像汽水那种浮上来的手感
    val shown = androidx.compose.runtime.remember {
        androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true }
    }
    androidx.compose.animation.AnimatedVisibility(
        visibleState = shown,
        enter = androidx.compose.animation.fadeIn(
            androidx.compose.animation.core.tween(160)
        ) + androidx.compose.animation.scaleIn(
            initialScale = 0.92f,
            animationSpec = androidx.compose.animation.core.tween(220),
        ),
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxSize().background(Color(0xF20A0A0B)),
        ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
        ) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "听歌模式",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "挑一个场景，整队换成这个口味的歌",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.55f),
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, "关闭", tint = Color.White.copy(alpha = 0.75f))
                }
            }
            Spacer(Modifier.height(16.dp))

            ListenModes.all.chunked(3).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { mode ->
                        val busy = loadingMode == mode.name
                        Box(
                            Modifier
                                .weight(1f)
                                .height(96.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(
                                    if (busy) Palette.Amber.copy(alpha = 0.28f)
                                    else Color(0xFF17171A)
                                )
                                .clickable(enabled = loadingMode == null) { onPick(mode) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(mode.emoji, fontSize = 24.sp)
                                Spacer(Modifier.height(7.dp))
                                Text(
                                    if (busy) "正在拉歌…" else mode.name,
                                    fontSize = 12.sp,
                                    color = if (busy) Palette.Amber else Color.White,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    // 补满 3 列
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
}

/** 音乐页顶部那条横向入口：常用几个 + 「全部」 */
@Composable
fun ListenModeStrip(
    onOpenAll: () -> Unit,
    onPick: (ListenMode) -> Unit,
) {
    val quick = listOf("治愈", "深夜EMO", "国风", "通勤必听", "动感健身", "粤语")
        .mapNotNull { n -> ListenModes.all.firstOrNull { it.name == n } }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "听歌模式",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "全部 ${ListenModes.all.size} 个  ›",
                fontSize = 11.sp,
                color = Palette.Amber,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onOpenAll)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            quick.forEach { mode ->
                Row(
                    Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .clickable { onPick(mode) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(mode.emoji, fontSize = 13.sp)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        mode.name,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
