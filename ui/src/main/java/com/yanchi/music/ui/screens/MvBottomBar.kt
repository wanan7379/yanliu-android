package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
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
import com.yanchi.music.ui.format.formatPlayTime
import com.yanchi.music.ui.theme.Palette

/**
 * MV 播放页底栏：B 站播放页那一套摆法。
 *
 * 0.28.0 重排（对齐 B 站真机截图）：原来第一行是「评论 / 弹幕开 / 设置」三个胶囊，
 * 第二行才是播放与档位；现在按 B 站的读法收成两行 ——
 *
 * ```
 *   进度条
 *   ▶/⏸   弹   00:15 / 07:09                倍速   自动
 * ```
 *
 * 主行只放 B 站底部那几件事（暂停、弹幕开关、时间、倍速、自动），
 * 本站特有的档位与入口（画质 / 分P / 视窗 / 评论 / 设置）走进度条上方那一行。
 * **没有的控件不放**：B 站的「字幕」要字幕轨、我们只取弹幕，没有字幕数据就不摆。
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
    /** 连播下一支（B 站底栏那个「自动」）；来源是播放设置里的同一份状态 */
    autoNext: Boolean,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onPickQuality: (MvVariant) -> Unit,
    onPickPage: (VideoPart) -> Unit,
    onSpeed: (Float) -> Unit,
    onCycleScale: () -> Unit,
    onToggleAutoNext: () -> Unit,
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
        // 进度条上方一行：本站特有的档位与入口，右对齐（B 站没有这几项，所以不占主行）
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            if (variants.size > 1) {
                Box {
                    Chip(
                        text = quality.ifBlank { "画质" },
                        active = quality.isNotBlank(),
                        onClick = { qualitySheet = true; onInteract() },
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
                    Chip(
                        text = "P$pageIndex/${pages.size}",
                        active = pageIndex > 1,
                        onClick = { pageSheet = true; onInteract() },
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
            // 视窗：铺满 / 适应 / 拉伸 可调，点一下换下一档
            Chip(
                text = if (scaleMode == VideoScale.AUTO) {
                    "视窗 自动·" + effectiveScale.label
                } else {
                    "视窗 " + scaleMode.label
                },
                active = scaleMode != VideoScale.AUTO,
                onClick = { onCycleScale(); onInteract() },
            )
            Spacer(Modifier.width(6.dp))
            // 评论与设置原来占主行的两个胶囊，这里收成图标（B 站主行没有它们）
            Icon(
                Icons.Rounded.Forum,
                contentDescription = "评论",
                tint = Color.White,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable {
                        onOpenComments()
                        onInteract()
                    }
                    .padding(6.dp),
            )
            if (commentCount > 0) {
                Text(
                    text = if (commentCount > 9_999) "9999+" else commentCount.toString(),
                    fontSize = 10.sp,
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.padding(start = 1.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Rounded.Settings,
                contentDescription = "设置",
                tint = Color.White,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable {
                        onOpenSettings()
                        onInteract()
                    }
                    .padding(6.dp),
            )
        }
        PlayerSeekBar(
            // 横向拖动时进度条跟着手指走（以前只有中间那个时间气泡在动）
            positionMs = scrubMs ?: positionMs,
            durationMs = durationMs,
            onSeek = onSeek,
            // 拖的过程中就一直在刷新计时，否则拖到一半控件自己收起来
            onInteract = onInteract,
        )
        Spacer(Modifier.height(8.dp))
        // 主行（B 站摆法）：播放键 → 弹幕开关 → 时间 …… 倍速 → 自动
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
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            DanmakuBox(on = danmakuOn, onClick = { onToggleDanmaku(); onInteract() })
            if (durationMs > 0L) {
                Spacer(Modifier.width(10.dp))
                Text(
                    text = formatPlayTime(scrubMs ?: positionMs) + " / " + formatPlayTime(durationMs),
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.9f),
                )
            }
            Spacer(Modifier.weight(1f))
            Box {
                Chip(
                    text = if (playbackSpeed == 1f) "倍速" else trimSpeed(playbackSpeed) + "x",
                    active = playbackSpeed != 1f,
                    onClick = { speedSheet = true; onInteract() },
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
            Spacer(Modifier.width(8.dp))
            // 「自动」＝ 连播下一支（B 站底栏同位置的同名开关）；到最后一支时由页面收尾
            Chip(
                text = "自动",
                active = autoNext,
                onClick = { onToggleAutoNext(); onInteract() },
            )
        }
    }
}

/** 底栏上的小胶囊：统一高度与描边，跟弹幕开关一个视觉语言 */
@Composable
private fun Chip(text: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text = text,
        fontSize = 11.sp,
        color = if (active) Color.Black else Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) Palette.Amber else Color(0x66000000))
            .then(
                if (active) Modifier else Modifier.border(
                    1.dp,
                    Color.White.copy(alpha = 0.28f),
                    RoundedCornerShape(50),
                ),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    )
}
