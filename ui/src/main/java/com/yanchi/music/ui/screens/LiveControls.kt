package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.model.LivePlay
import com.yanchi.music.ui.theme.Palette

/**
 * 直播间的控件，按「直播间里真正会发生的事」分层 —— 不是把点播播放器那套进度条/倍速搬过来：
 *
 * - **直播没有进度**：没有进度条、没有快进快退、没有上下集，所以底栏不是控制条，而是「说话的地方」。
 * - **直播是一次长连接**：会断流、会掉线、会过期，所以「刷新/重连」是一等动作，常驻在右侧。
 * - **直播的核心是弹幕**：弹幕要常显、要能一键关掉；它盖在画面上，所以控件尽量往边角收，别压中间。
 * - **直播是别人的现场**：主播名、头像、人气、关不关注，比「这条流是什么格式」重要得多，这些放顶栏。
 * - **直播会下播**：未开播 / 已下播 / 断流是常态，要有能看懂的中场卡片，而不是一行红字。
 *
 * 于是分成三块 + 一张卡片：
 * 1. [LiveTopBar]：返回、主播（头像/名字/关注）、人气、刷新 —— 身份与状态。
 * 2. [LiveActionRail]：弹幕开关 / 画质 / 全屏 —— 竖屏单手够得着的竖排，抖音、B 站直播间都是这个位置。
 * 3. 底栏：说点什么。只在这个源真能发的时候画。
 * 4. [LiveOffAirCard] / [LiveRetryCard]：未开播与断流的中场，给的是「再查一次」而不是干瞪眼。
 */

/** 顶栏一条：返回、主播、关注、人气、刷新 */
@Composable
internal fun LiveTopBar(
    room: LiveRoom,
    followed: Boolean,
    online: Long,
    hint: String,
    onClose: () -> Unit,
    onToggleFollow: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 横屏（全屏）态压成一行更薄的一版：头像 30→24、标题降到 10sp、刷新收进右侧竖排。
     * 横屏的可视高度本来就少，顶栏按竖屏那套排会把画面压掉一条。
     */
    compact: Boolean = false,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xE6101012), Color(0xB3101012), Color(0x00101012)),
                ),
            )
            .statusBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = 4.dp,
                    end = 8.dp,
                    top = if (compact) 2.dp else 6.dp,
                    bottom = if (compact) 2.dp else 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(if (compact) 30.dp else 36.dp).clip(CircleShape).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack, "返回",
                    tint = Color.White, modifier = Modifier.size(if (compact) 19.dp else 21.dp),
                )
            }
            if (room.avatar.isNotBlank()) {
                AsyncImage(
                    model = room.avatar,
                    contentDescription = null,
                    modifier = Modifier.size(if (compact) 24.dp else 30.dp).clip(CircleShape),
                )
            } else {
                Box(
                    Modifier.size(if (compact) 24.dp else 30.dp).clip(CircleShape)
                        .background(Color(0x33FFFFFF)),
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    room.anchor.ifBlank { "直播间" },
                    color = Color.White,
                    fontSize = if (compact) 12.sp else 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    room.title.ifBlank { "—" },
                    color = Color(0x99FFFFFF),
                    fontSize = if (compact) 10.sp else 11.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (online > 0L) {
                // 以前是「👁 1.2万」：emoji 跟着系统字形变，跟右边那个按钮挤在一起也分不清边界
                Row(
                    modifier = Modifier.padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.Visibility, contentDescription = "在看人数",
                        tint = Color(0xFFD6D6DA), modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(compactCount(online), color = Color(0xFFD6D6DA), fontSize = 11.sp)
                }
            }
            Text(
                if (followed) "已关注" else "关注",
                color = if (followed) Color(0xFFD6D6DA) else Color(0xFF101012),
                fontSize = 11.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (followed) Color(0x33FFFFFF) else Palette.Amber)
                    .clickable { onToggleFollow() }
                    .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 4.dp),
            )
            // 横屏时这颗收进右侧竖排（见 [LiveActionRail] 的 onRefresh），这里不画
            if (!compact) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onRefresh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Refresh, "刷新", tint = Color.White, modifier = Modifier.size(19.dp))
                }
            }
        }
        if (hint.isNotBlank()) {
            Text(
                hint, color = Color(0xFFFF9A5A), fontSize = 11.sp,
                modifier = Modifier.padding(start = 50.dp, end = 14.dp, bottom = if (compact) 4.dp else 8.dp),
            )
        }
    }
}

/**
 * 右侧竖排动作。只在「真有这功能」时出现，画一个点了没反应的按钮是最糟的体验：
 * - 弹幕开关：源给了弹幕流才画；
 * - 画质：只有一个档位就不画（语音房、斗鱼兜底都是这样）；
 * - 全屏：有原生画面才画，网页兜底与语音房没有可全屏的东西。
 */
@Composable
internal fun LiveActionRail(
    danmakuAvailable: Boolean,
    danmakuOn: Boolean,
    qualityCount: Int,
    fullscreen: Boolean,
    hasPicture: Boolean,
    onToggleDanmaku: () -> Unit,
    onQuality: () -> Unit,
    onToggleFullscreen: () -> Unit,
    /**
     * 小窗**状态**：null = 这个源/这台机不支持（网页兜底、语音房不画这颗）。
     * 不是「点一下进小窗」的动作——点了只是把这个开关翻一面，按钮本身显示的就是当前状态。
     */
    onTogglePip: (() -> Unit)? = null,
    /** 当前小窗开关状态；关着时按钮置灰，按 Home 也不会进小窗（直播仍然后台出声） */
    pipOn: Boolean = false,
    /**
     * 刷新（重取流）：横屏顶栏不放它，改在这里；null = 不摆（竖屏仍在顶栏）。
     * 直播断流是常态，这颗要在「手够得着」的地方，而不是顶栏最右角。
     */
    onRefresh: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.padding(end = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (danmakuAvailable) {
            RailButton(
                icon = { Icon(Icons.Rounded.Forum, null, tint = if (danmakuOn) Color.White else Color(0x80FFFFFF), modifier = Modifier.size(20.dp)) },
                label = if (danmakuOn) "弹幕开" else "弹幕关",
                dim = !danmakuOn,
                onClick = onToggleDanmaku,
            )
        }
        if (qualityCount > 1) {
            RailButton(
                icon = { Icon(Icons.Rounded.Settings, null, tint = Color.White, modifier = Modifier.size(20.dp)) },
                label = "画质",
                dim = false,
                onClick = onQuality,
            )
        }
        if (hasPicture && onTogglePip != null) {
            RailButton(
                icon = {
                    Icon(
                        Icons.Rounded.PictureInPictureAlt, null,
                        tint = if (pipOn) Color.White else Color(0x66FFFFFF),
                        modifier = Modifier.size(20.dp),
                    )
                },
                label = if (pipOn) "小窗开" else "小窗关",
                dim = !pipOn,
                onClick = onTogglePip,
            )
        }
        if (hasPicture) {
            RailButton(
                icon = {
                    Icon(
                        if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                        null, tint = Color.White, modifier = Modifier.size(20.dp),
                    )
                },
                label = if (fullscreen) "退出全屏" else "全屏",
                dim = false,
                onClick = onToggleFullscreen,
            )
        }
        if (onRefresh != null) {
            RailButton(
                icon = { Icon(Icons.Rounded.Refresh, null, tint = Color.White, modifier = Modifier.size(20.dp)) },
                label = "刷新",
                dim = false,
                onClick = onRefresh,
            )
        }
    }
}

@Composable
private fun RailButton(
    icon: @Composable () -> Unit,
    label: String,
    dim: Boolean,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(40.dp)
                .clip(CircleShape)
                // 半透明底再压一层描边：深色画面上「小窗」和「全屏退出」两个方框图标会糊在一起，
                // 描边给它们各自一个边；9sp 的字提到 10sp（2.5K 屏上 9sp 只有一毫米高）。
                .background(if (dim) Color(0x66000000) else Color(0x99000000))
                .border(1.dp, Color(0x26FFFFFF), CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { icon() }
        Text(
            label,
            color = if (dim) Color(0xA6FFFFFF) else Color(0xEBFFFFFF),
            fontSize = 10.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

/**
 * 画质选择：居中单选弹窗。
 *
 * 直播间档位一般 2~4 个，横排胶囊塞在顶栏会把标题和全屏挤没。
 * 换成弹窗：点一下就关，不用在顶栏找位置，也不会因为档位多而改布局。
 */
@Composable
internal fun LiveQualityDialog(
    play: LivePlay,
    current: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xF21C1C20))
                .padding(vertical = 8.dp),
        ) {
            Text(
                "画质", color = Color.White, fontSize = 15.sp,
                modifier = Modifier.padding(start = 18.dp, top = 10.dp, bottom = 6.dp),
            )
            play.qualities.forEach { q ->
                val on = q.key == current || (current.isBlank() && q.label == play.quality)
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            onPick(q.key)
                            onDismiss()
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = on, onClick = null)
                    Text(
                        q.label, color = Color.White, fontSize = 14.sp,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}

/**
 * 底栏容器：只在能发弹幕时用，给一条压暗的底，输入框才看得清。
 *
 * 写成 `BoxScope` 扩展是为了自己保证贴底：根容器是 `Box`（默认 TopStart），
 * 只写 `fillMaxWidth()` 而不 align，输入框会跑到屏幕最上面、压在状态栏上。
 * 贴底这件事别指望调用方记得加 align。
 */
@Composable
internal fun BoxScope.LiveBottomScrim(content: @Composable () -> Unit) {
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0x00101012), Color(0xC7101012)),
                ),
            )
            .navigationBarsPadding(),
        // 内容也从底部排起：键盘弹起时输入框贴着键盘上沿，而不是被顶到画面顶上
        contentAlignment = Alignment.BottomCenter,
    ) { content() }
}

/**
 * 未开播：中场卡片。
 *
 * 原来这里是一行不显眼的红字（「主播未开播，点右上角刷新再查一次」），视频区还是黑的 ——
 * 用户分不清是没开播、网络慢、还是 App 坏了。直播平台统一做法是给一张卡片：
 * 谁没开播、什么时候查的、点一下再查。
 */
@Composable
internal fun LiveOffAirCard(
    room: LiveRoom,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xE61A1A1E))
            .padding(horizontal = 22.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (room.avatar.isNotBlank()) {
            AsyncImage(
                model = room.avatar, contentDescription = null,
                modifier = Modifier.size(64.dp).clip(CircleShape),
            )
        }
        Text(
            room.anchor.ifBlank { "主播" },
            color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp),
        )
        Text(
            "主播未开播",
            color = Color(0xB3FFFFFF), fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            "等一下再点下面查一次；主播可能在别处已经开了",
            color = Color(0x66FFFFFF), fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        Box(
            Modifier.padding(top = 14.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Palette.Amber)
                .clickable(onClick = onRefresh)
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("再查一次", color = Color(0xFF101012), fontSize = 13.sp)
        }
    }
}

/** 断流 / 取不到流：同一张卡片的位置，换一句话和一个按钮，别让画面下面只剩黑 */
@Composable
internal fun LiveRetryCard(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xE61A1A1E))
            .padding(horizontal = 22.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("这条流没播起来", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(
            message,
            color = Color(0xB3FFB48A), fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
        Box(
            Modifier.padding(top = 14.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x33FFFFFF))
                .clickable(onClick = onRetry)
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("重试", color = Color.White, fontSize = 13.sp)
        }
    }
}
