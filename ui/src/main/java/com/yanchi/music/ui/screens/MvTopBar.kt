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
    nodes: List<String>,
    currentUrl: String?,
    isLandscape: Boolean,
    immersive: Boolean,
    onClose: () -> Unit,
    onPickNode: (String) -> Unit,
    onRotate: () -> Unit,
    onToggleImmersive: () -> Unit,
    onPip: (() -> Unit)? = null,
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
        if (onPip != null) {
            IconButton(
                // 手动进系统小窗：给「不想按 Home，只想一边刷别的」的人一条路
                onClick = {
                    onTouch()
                    onPip()
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PictureInPictureAlt,
                    contentDescription = "进入画中画小窗",
                    tint = Color.White,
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
