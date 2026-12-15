package com.yanchi.music.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.Notice
import com.yanchi.music.ui.NoticeKind
import com.yanchi.music.ui.label
import com.yanchi.music.ui.theme.Palette
import kotlinx.coroutines.delay

/** 分类对应的强调色：失败用橙、登录用灰蓝、会员用紫，信息用橙 */
private fun tintOf(kind: NoticeKind): Color = when (kind) {
    NoticeKind.Info -> Palette.Amber
    NoticeKind.Network -> Color(0xFFE5534B)
    NoticeKind.Login -> Color(0xFF5B8DEF)
    NoticeKind.Paid -> Color(0xFFB07CF0)
    NoticeKind.Schema -> Color(0xFF9AA0A6)
    NoticeKind.SourceOff -> Palette.Amber
}

/**
 * 一条提示：条状卡片压在迷你播放条上方。
 * 有 [Notice.actionLabel] 就出一个按钮（去登录 / 重试），点它执行动作再自动收起；
 * 5 秒没人动也自己收起 —— 不做成弹窗，播放中不打断。
 */
@Composable
fun NoticeBar(
    notice: Notice?,
    modifier: Modifier = Modifier,
) {
    var shown by remember(notice) { mutableStateOf(notice != null) }
    LaunchedEffect(notice) {
        if (notice != null) {
            shown = true
            delay(5000)
            shown = false
        }
    }
    AnimatedVisibility(
        visible = shown && notice != null,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        val n = notice ?: return@AnimatedVisibility
        val tint = tintOf(n.kind)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xEE1B1C1E))
                .clickable { shown = false }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左侧一条 3dp 的竖线当分类标记，不靠图标也不靠颜色堆叠
            Column(
                Modifier
                    .width(3.dp)
                    .background(tint, RoundedCornerShape(2.dp))
                    .padding(top = 0.dp),
            ) { Spacer(Modifier.fillMaxWidth()) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text(n.kind.label(), fontSize = 10.sp, color = tint, fontWeight = FontWeight.SemiBold)
                Text(n.text, fontSize = 12.sp, color = Color.White.copy(alpha = 0.92f), maxLines = 3)
            }
            if (n.actionLabel != null && n.onAction != null) {
                Spacer(Modifier.width(10.dp))
                Text(
                    text = n.actionLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(tint)
                        .clickable {
                            shown = false
                            n.onAction.invoke()
                        }
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }
    }
}
