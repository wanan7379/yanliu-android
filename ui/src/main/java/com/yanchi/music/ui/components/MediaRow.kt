package com.yanchi.music.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 列表里的一行媒体（歌、集、视频、主播）。五个插槽：
 *
 *  1. leading   —— 序号 / 封面 / 头像（调用方给，尺寸自己定，统一 40–46dp 圆角）
 *  2. title     —— 主标题，一行省略
 *  3. subtitle  —— 副标题（歌手 / 来源 / 播放量），可为空
 *  4. trailing  —— 右侧（时长 / 更多按钮）
 *  5. onClick   —— 整行点击
 *
 * 为什么抽这个：`QueueRow`、`HistorySongRow`、`VideoHistoryRow`、`AlbumRow` 四个
 * 文件里各写了一遍同样的「序号+封面+两行字+时长」，改一下间距要改四处，还容易只改到两处。
 * 视觉细节用参数留口子（字号、加粗、左右边距、副标题颜色），不靠调用方自己再包一层 Row。
 */
@Composable
fun MediaRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    /** 标题要带角标/高亮时用这个插槽替代 [title] 的纯文本 */
    titleContent: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit = {},
    /** 左右内边距：音乐页 18dp、我的页 12dp，各页按自己的版式传 */
    padH: Dp = 18.dp,
    padV: Dp = 9.dp,
    /** leading 和文字之间 */
    gap: Dp = 12.dp,
    titleSize: TextUnit? = null,
    titleLineHeight: TextUnit? = null,
    /** 视频标题常是两行，歌名一行就够 */
    titleMaxLines: Int = 1,
    /** SemiBold 用 titleBold；Medium 之类的传 titleWeight */
    titleWeight: FontWeight? = null,
    titleBold: Boolean = false,
    subtitleSize: TextUnit = 11.sp,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = padH, vertical = padV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 1. leading
        if (leading != null) {
            leading()
            Spacer(Modifier.width(gap))
        }

        // 2 + 3. 标题与副标题
        Column(modifier = Modifier.weight(1f)) {
            if (titleContent != null) {
                titleContent()
            } else if (titleSize != null) {
                Text(
                    text = title,
                    fontSize = titleSize,
                    lineHeight = titleLineHeight ?: TextUnit.Unspecified,
                    fontWeight = titleWeight ?: if (titleBold) FontWeight.Bold else FontWeight.Normal,
                    color = titleColor,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = titleWeight ?: if (titleBold) FontWeight.Bold else FontWeight.Normal,
                        lineHeight = titleLineHeight ?: MaterialTheme.typography.bodyMedium.lineHeight,
                    ),
                    color = titleColor,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = subtitleSize,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 4. trailing
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}
