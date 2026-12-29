package com.yanchi.music.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.Notice
import com.yanchi.music.ui.NoticeKind
import com.yanchi.music.ui.NoticeRoute
import com.yanchi.music.ui.label
import com.yanchi.music.ui.theme.Palette
import kotlinx.coroutines.delay

/** 分类对应的强调色：失败用红、登录用蓝、会员用紫，信息用橙 */
private fun tintOf(kind: NoticeKind): Color = when (kind) {
    NoticeKind.Info -> Palette.Amber
    NoticeKind.Network -> Color(0xFFE5534B)
    NoticeKind.Login -> Color(0xFF5B8DEF)
    NoticeKind.Paid -> Color(0xFFB07CF0)
    NoticeKind.Schema -> Color(0xFF9AA0A6)
    NoticeKind.SourceOff -> Palette.Amber
}

/**
 * 全局提示：**顶部悬浮的小卡片**。
 *
 * 以前它是一条压在迷你播放条上方的横条 —— 视频流、直播间、全屏播放页都没有迷你条，
 * 于是提示要么错位，要么被播放控件和底栏夹在中间（0.24.25 真机截图：「已切到 B 站播放」
 * 卡在进度条与底栏之间）。现在统一浮在状态栏下面，任何页面（含 MV 全屏、直播间）都看得见。
 *
 * 两种动作：
 * - [Notice.actionLabel] + [Notice.onAction]：带动作的提示，例如「去登录」「重试」；
 * - [Notice.route]：带页面跳转的弱提示，右侧出「查看」，点了由界面层导航过去。
 *
 * 卡片本身可点：有 route 就跳过去，没有就收起。4.5 秒没人理自己走；
 * 不做成弹窗、不抢焦点 —— 播放中不打断。
 */
@Composable
fun NoticeBar(
    notice: Notice?,
    modifier: Modifier = Modifier,
    /** 点「查看」时把路由交给界面层翻译成导航；null = 只显示文案，不画入口 */
    onRoute: ((NoticeRoute) -> Unit)? = null,
) {
    var shown by remember(notice) { mutableStateOf(notice != null) }
    LaunchedEffect(notice) {
        if (notice != null) {
            shown = true
            delay(4500)
            shown = false
        }
    }
    AnimatedVisibility(
        visible = shown && notice != null,
        modifier = modifier,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
    ) {
        val n = notice ?: return@AnimatedVisibility
        val tint = tintOf(n.kind)
        val jump = n.route?.takeIf { onRoute != null }
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp))) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // 深色玻璃卡片 + 一抹分类色描边：压在亮画面（视频/直播/网页兜底）上也分得清层级
                    .shadow(10.dp, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xF2141517))
                    .border(1.dp, tint.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .clickable {
                        shown = false
                        if (jump != null && onRoute != null) {
                            com.yanchi.music.core.log.YLog.i("ui", "提示点击 -> 跳转 ${jump::class.simpleName}")
                            onRoute(jump)
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 分类色只出现在这条竖线、分类名和右侧入口上，正文保持白 —— 不靠图标堆信息
                Box(Modifier.width(3.dp).background(tint, RoundedCornerShape(2.dp))) {
                    Spacer(Modifier.fillMaxWidth().padding(top = 24.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    Text(n.kind.label(), fontSize = 10.sp, color = tint, fontWeight = FontWeight.SemiBold)
                    Text(
                        n.text,
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.94f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (n.actionLabel != null && n.onAction != null) {
                    Spacer(Modifier.width(8.dp))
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
                } else if (jump != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${n.routeLabel} ›",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tint,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(tint.copy(alpha = 0.14f))
                            .clickable {
                                shown = false
                                onRoute?.invoke(jump)
                            }
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}
