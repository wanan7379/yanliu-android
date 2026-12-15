package com.yanchi.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.ui.theme.Palette

/**
 * 卡片（图 + 底部标题副标题）的统一壳子。
 *
 * 以前这张脸写了三遍：`RecommendCard`（渐变 + 封面 + 角标图标 + 19sp 标题）、
 * `HistoryCard`（纯封面 + 底部黑渐变 + 12sp 标题），同一个样子在三处各调一遍 dp/sp，
 * 改一个圆角要改三处。现在只留这一处版式，谁要变样只传参数。
 *
 * 版式：下半部分是渐变压暗（有封面就有，没封面就是纯色/渐变底），
 * 文字始终贴底左对齐；角标图标可选，放在右上。
 */
@Composable
fun MediaCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 固定宽度（横向滚动列表里用）；null = 跟着父容器铺满 */
    width: Dp? = null,
    height: Dp = 148.dp,
    corner: Dp = 16.dp,
    coverUrl: String? = null,
    /** 没封面时的渐变底；有封面时当底色垫在封面下面 */
    gradient: List<Color>? = null,
    /** 封面压暗程度：有文字压在图上时要降一点 */
    coverAlpha: Float = 1f,
    badge: ImageVector? = null,
    titleSize: Int = 12,
    subtitleSize: Int = 10,
    titleWeight: FontWeight = FontWeight.Bold,
    titleMaxLines: Int = 2,
) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = modifier
            .let { if (width != null) it.width(width) else it.fillMaxSize() }
            .height(height)
            .clip(shape)
            .background(gradient?.let { Brush.linearGradient(it) } ?: Brush.linearGradient(
                listOf(Color(0xFF232428), Color(0xFF16171A))
            ))
            .clickable(onClick = onClick),
    ) {
        if (!coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = coverUrl,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                alpha = coverAlpha,
                modifier = Modifier.fillMaxSize(),
            )
            // 底下压一层黑渐变，白字才不会糊在图里
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.22f), Color.Black.copy(alpha = 0.86f))
                    )
                )
            )
        }
        if (badge != null) {
            Icon(
                imageVector = badge,
                contentDescription = null,
                tint = Palette.Amber.copy(alpha = 0.22f),
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 10.dp, top = 8.dp).size(34.dp),
            )
        }
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 11.dp, vertical = 10.dp)) {
            Text(
                text = title,
                fontSize = titleSize.sp,
                lineHeight = (titleSize + 4).sp,
                fontWeight = titleWeight,
                color = Color.White,
                maxLines = titleMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = subtitleSize.sp,
                color = Color.White.copy(alpha = 0.66f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
