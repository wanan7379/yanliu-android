package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * MV 播放页顶栏：返回 + 标题/来源 + 节点切换 + 转屏 + 沉浸。
 *
 * 从 `MvPlayerScreen` 的那个大 Composable 里搬出来的第一段。搬的原则是「只搬画法，
 * 状态还留在页面上」——所以这里没有自己的 `remember(mv.id)`，`nodeSheet` 也只管自己的
 * 下拉开合，点节点还是回调给页面去换源。
 */
@Composable
internal fun MvTopBar(
    title: String,
    subtitle: String,
    /** UP 主头像：B 站顶栏是「返回 · 标题 · 头像 + 昵称」，这里就补这一颗 */
    authorAvatar: String? = null,
    nodes: List<String>,
    currentUrl: String?,
    isLandscape: Boolean,
    immersive: Boolean,
    onClose: () -> Unit,
    onPickNode: (String) -> Unit,
    onRotate: () -> Unit,
    onToggleImmersive: () -> Unit,
    /** 小窗开关的页内入口：点了只翻状态，不直接进小窗（进小窗由按 Home 触发） */
    onTogglePip: (() -> Unit)? = null,
    /** 小窗当前状态；关着时这颗按钮置灰 */
    pipOn: Boolean = false,
    onTouch: () -> Unit,
) {
    var nodeSheet by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x99000000))
            .statusBarsPadding()
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Rounded.ArrowBack, contentDescription = "关闭", tint = Color.White)
        }
        // 头像（B 站那一颗）：拿不到就在标题前留空，不画默认灰头像
        if (!authorAvatar.isNullOrBlank()) {
            coil3.compose.AsyncImage(
                model = authorAvatar,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier
                    .size(24.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(Color.White.copy(alpha = 0.16f)),
            )
            Spacer(Modifier.width(6.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (nodes.size > 1) {
            Box {
                Text(
                    text = "节点",
                    fontSize = 11.sp,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x66000000))
                        .clickable {
                            nodeSheet = true
                            onTouch()
                        }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                )
                DropdownMenu(
                    expanded = nodeSheet,
                    onDismissRequest = { nodeSheet = false },
                ) {
                    nodes.forEachIndexed { i, u ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "节点 ${i + 1} · " + (runCatching { java.net.URI(u).host }.getOrNull() ?: u) +
                                        if (u == currentUrl) " · 当前" else "",
                                    fontSize = 12.sp,
                                )
                            },
                            onClick = {
                                nodeSheet = false
                                if (u != currentUrl) onPickNode(u)
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
        }
        if (onTogglePip != null) {
            IconButton(
                // 这颗是**状态**，不是「快进小窗」：点一下只把开关翻一面。
                // 关掉时置灰，表示按 Home 不会缩成小窗（片子照常后台出声、实例不销毁）。
                onClick = {
                    onTouch()
                    onTogglePip()
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PictureInPictureAlt,
                    contentDescription = if (pipOn) "关闭画中画小窗" else "打开画中画小窗",
                    tint = if (pipOn) Color.White else Color(0x66FFFFFF),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        IconButton(
            onClick = onRotate,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ScreenRotation,
                contentDescription = if (isLandscape) "转成竖屏" else "转成横屏",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(
            // 进沉浸：藏系统栏 + 收控件；再点一次（或点画面）回来
            onClick = onToggleImmersive,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = if (immersive) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                contentDescription = if (immersive) "退出沉浸" else "进入沉浸",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(4.dp))
    }
}
