package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.data.model.MvVariant
import com.yanchi.music.data.model.VideoScale
import com.yanchi.music.data.source.VideoPart
import com.yanchi.music.ui.components.PlayerSeekBar
import com.yanchi.music.ui.theme.Palette

/**
 * MV 播放页底栏：一排入口 + 进度条 + 播放/画质/分P/倍速/视窗。
 *
 * 从 `MvPlayerScreen` 那个大 Composable 里搬出来的第二段。跟顶栏一样只搬画法：
 * 播放状态、进度、当前档位全在页面上，这里只有三个下拉的展开与否（那是纯展示状态）。
 *
 * 各入口的排列有讲究，别随手挪：画质/分P/倍速贴着播放键，视窗在最右——
 * 顶栏留的是标题、节点、旋转、沉浸，两栏不重复功能。
 */
@Composable
internal fun MvBottomBar(
    modifier: Modifier = Modifier,
    quality: String,
    variants: List<MvVariant>,
    pages: List<VideoPart>,
    pageIndex: Int,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    /** 拖动中的预览位置；不为空时进度条按它画 */
    scrubMs: Long?,
    playbackSpeed: Float,
    scaleMode: VideoScale,
    /** 自动档下实际选中的那一档，用来显示「自动·720P」 */
    effectiveScale: VideoScale,
    commentCount: Int,
    danmakuOn: Boolean,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onPickQuality: (MvVariant) -> Unit,
    onPickPage: (VideoPart) -> Unit,
    onSpeed: (Float) -> Unit,
    onCycleScale: () -> Unit,
    onOpenComments: () -> Unit,
    onToggleDanmaku: () -> Unit,
    onOpenSettings: () -> Unit,
    /** 任何一次操作都要重置「控件自动收」的计时 */
    onInteract: () -> Unit,
) {
    var qualitySheet by remember { mutableStateOf(false) }
    var pageSheet by remember { mutableStateOf(false) }
    var speedSheet by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color(0xC0000000)),
                )
            )
            .navigationBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 30.dp, bottom = 6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionChip(
                icon = Icons.Rounded.Forum,
                label = if (commentCount > 0) "$commentCount 条评论" else "评论",
                onClick = {
                    onOpenComments()
                    onInteract()
                },
            )
            Spacer(Modifier.width(8.dp))
            ActionChip(
                icon = Icons.Rounded.Forum,
                label = if (danmakuOn) "弹幕 开" else "弹幕 关",
                active = danmakuOn,
                onClick = {
                    onToggleDanmaku()
                    onInteract()
                },
            )
            Spacer(Modifier.weight(1f))
            ActionChip(
                icon = Icons.Rounded.Settings,
                label = "设置",
                onClick = {
                    onOpenSettings()
                    onInteract()
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        PlayerSeekBar(
            // 横向拖动时进度条跟着手指走（以前只有中间那个时间气泡在动）
            positionMs = scrubMs ?: positionMs,
            durationMs = durationMs,
            onSeek = onSeek,
            // 拖的过程中就一直在刷新计时，否则拖到一半控件自己收起来
            onInteract = onInteract,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onTogglePlay,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) "暂停" else "播放",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            if (variants.size > 1) {
                Box {
                    Text(
                        text = quality.ifBlank { "画质" },
                        fontSize = 11.sp,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x66000000))
                            .clickable {
                                qualitySheet = true
                                onInteract()
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                    DropdownMenu(
                        expanded = qualitySheet,
                        onDismissRequest = { qualitySheet = false },
                    ) {
                        variants.forEach { v ->
                            DropdownMenuItem(
                                text = {
                                    Text(v.label + if (v.label == quality) " · 当前" else "")
                                },
                                onClick = {
                                    qualitySheet = false
                                    onPickQuality(v)
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            if (pages.size > 1) {
                Box {
                    Text(
                        text = "P$pageIndex/${pages.size}",
                        fontSize = 11.sp,
                        color = if (pageIndex > 1) Palette.Amber else Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x66000000))
                            .clickable {
                                pageSheet = true
                                onInteract()
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                    DropdownMenu(
                        expanded = pageSheet,
                        onDismissRequest = { pageSheet = false },
                    ) {
                        pages.forEach { p ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "P${p.page} " + p.part.ifBlank { "第 ${p.page} 段" } +
                                            if (p.page == pageIndex) " · 当前" else "",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                onClick = {
                                    pageSheet = false
                                    if (p.page != pageIndex) onPickPage(p)
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            Box {
                Text(
                    text = if (playbackSpeed == 1f) "倍速" else trimSpeed(playbackSpeed) + "x",
                    fontSize = 11.sp,
                    color = if (playbackSpeed == 1f) Color.White else Palette.Amber,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x66000000))
                        .clickable {
                            speedSheet = true
                            onInteract()
                        }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                )
                DropdownMenu(
                    expanded = speedSheet,
                    onDismissRequest = { speedSheet = false },
                ) {
                    listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { v ->
                        DropdownMenuItem(
                            text = {
                                Text(trimSpeed(v) + "x" + if (v == playbackSpeed) " · 当前" else "")
                            },
                            onClick = {
                                speedSheet = false
                                onSpeed(v)
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            // 视窗：铺满 / 适应 / 拉伸 可调，点一下换下一档（挪到最右，和后台播放换了位）
            Text(
                text = if (scaleMode == VideoScale.AUTO) {
                    "视窗 自动·" + effectiveScale.label
                } else {
                    "视窗 " + scaleMode.label
                },
                fontSize = 11.sp,
                color = if (scaleMode == VideoScale.AUTO) Color.White else Palette.Amber,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x66000000))
                    .clickable {
                        onCycleScale()
                        onInteract()
                    }
                    .padding(horizontal = 9.dp, vertical = 5.dp),
            )
        }
    }
}
