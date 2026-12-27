package com.yanchi.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yanchi.music.core.source.QualityGate
import com.yanchi.music.data.model.Quality
import com.yanchi.music.ui.theme.Palette

/**
 * 音质小标签：**看得小、点得大**。
 *
 * 以前它是裸的一行 10sp 文字（加上下 padding 也就十几 dp 高），手指根本点不中，
 * 用户的实际感受就是「音质点击没反应」。视觉保持原样，热区撑到 44dp（Material 的最小触摸目标）。
 * 点击不画水波纹：热区比可见区域大一圈，波纹会溢到旁边的字上，看着像点错地方。
 */
@Composable
fun QualityChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .height(44.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) Palette.Amber else Palette.Amber.copy(alpha = 0.45f),
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(Palette.Amber.copy(alpha = 0.14f))
                .padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

/**
 * 音质档位选择：音乐页和播放页共用这一个弹层。
 *
 * 三条是与上次那次「点了没反应」直接相关的：
 * 1. **只列这个源真能给出的档位**。以前不支持的档也排出来还打勾，菜单和实际播放自相矛盾。
 * 2. **勾打在「实际正在放」的那一档上**，不是用户点过的那一档——点了无损、源只给标准时，
 *    勾必须停在标准，否则界面就是在撒谎。
 * 3. 顶部把「已选」和「实际」的差值直接说出来，不让用户自己去猜为什么点了没变化。
 */
@Composable
fun QualityPickerDialog(
    sourceId: String,
    actual: Quality?,
    selected: Quality?,
    onPick: (Quality) -> Unit,
    onDismiss: () -> Unit,
) {
    val supported = remember(sourceId) {
        Quality.fallbackChain.filter { QualityGate.isSupported(sourceId, it) }
    }
    val shown = actual ?: selected
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = Palette.Amber

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth(0.78f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    // 吃掉点击：以前这里写的是 clickable(enabled=false)，那等于不参与命中测试，
                    // 点行与行之间的空隙会穿透到遮罩上，把弹层关掉
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {}
                    .padding(top = 20.dp, bottom = 6.dp),
            ) {
                Text(
                    "音质",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        actual == null -> "正在取流，拿到之后这里显示实际档位"
                        selected != null && selected != actual ->
                            "已选${selected.label}，这个源实际给的是${actual.label}"
                        else -> "正在播放 ${actual.label}"
                    },
                    fontSize = 11.sp,
                    color = dim,
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
                Spacer(Modifier.height(10.dp))
                if (supported.isEmpty()) {
                    Text(
                        "这个源没有可选的档位",
                        fontSize = 12.sp,
                        color = dim,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp),
                    )
                }
                Column(
                    Modifier
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    supported.forEach { q ->
                        val needSpec = QualityGate.loginSpecNeeded(sourceId, q)
                        val isCurrent = q == shown
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onPick(q) }
                                .padding(horizontal = 22.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                q.label,
                                fontSize = 15.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCurrent) accent else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (needSpec != null) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "需登录${needSpec.displayName}",
                                    fontSize = 10.sp,
                                    color = accent.copy(alpha = 0.8f),
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            if (isCurrent) {
                                Icon(Icons.Rounded.Check, "当前音质", tint = accent, modifier = Modifier.size(18.dp))
                            } else {
                                // 空圈占位：不然有勾和没勾的行文字长度不同，右边参差
                                Box(Modifier.size(18.dp))
                            }
                        }
                        Box(
                            Modifier
                                .padding(start = 22.dp, end = 22.dp)
                                .height(1.dp)
                                .fillMaxWidth()
                                .background(Color.White.copy(alpha = 0.06f)),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "取消",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                )
            }
        }
    }
}

/** 档位标签的兜底文案：还没拿到实际档位时给一个能点的壳，不要干脆不显示入口 */
fun qualityChipLabel(actual: Quality?, selected: Quality?): String =
    actual?.label ?: selected?.label ?: "音质"

/** 圆点占位（保留给以后要加的多选样式） */
@Composable
internal fun DotSpacer() = Box(Modifier.size(18.dp).clip(CircleShape))
