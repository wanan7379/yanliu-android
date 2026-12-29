package com.yanchi.music.ui.screens.mv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
/** 底部面板的统一外壳：半透明遮罩 + 圆角底板 + 标题栏 */
@Composable
fun SheetScaffold(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** 横屏时走右侧抽屉：贴屏幕右边、整高、占一半宽，左边留出画面 */
    side: Boolean = false,
    /** 内容自己纵向滚动（设置类面板用）。评论列表是 LazyColumn，不能套 verticalScroll，别开 */
    scrollable: Boolean = false,
    /** 底部额外留白：视频流页弹出时让出 App 自己的底部导航栏 */
    bottomSpace: Dp = 0.dp,
    /** 竖屏也锁 84% 高（评论列表要占满，别让 420dp 的天花板把列表压成一条缝） */
    fullHeight: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    // 之前是 0xF2（95% 不透），视频里白描边的大字会透上评论面板，看着像一块脏斑（0.24.4 真机截图）。
    // 面板就做死的，一点不透。
    val areaColor = Color(0xFF141416)
    // 遮罩单独一层放在最底下：原来遮罩和面板是父子关系（遮罩 clickable(onClose) 在外层），
    // 面板里的列表一拖动就被判定成「点空白关闭」，评论列表因此根本滚不动。
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                // 横屏抽屉不压暗左边画面：抖音是照常亮的，压一层黑看着像「暂停了」
                .background(if (side) Color(0x26000000) else Color(0x99000000))
                .clickable(onClick = onClose),
        )
        Column(
            Modifier
                .then(
                    if (side) {
                        // 抖音是硬贴边直角，没有浮起来的卡片感
                        Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .fillMaxWidth(0.5f)
                    } else {
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            // 可滚动面板给固定高度，内容才滚得起来（以前是 wrap，超出就被底栏吃掉）
                            .then(
                                when {
                                    scrollable -> Modifier.fillMaxHeight(0.84f)
                                    // 评论面板以前也锁死 84%：评论只有几条时，中间一大片空底，
                                    // 用户圈了两次「这块多余留白」（0.24.6 真机截图）。改成「最多 84%、
                                    // 内容少就贴内容」——列表自己 weight(fill=false) 撑到内容高度为止。
                                    fullHeight -> Modifier.heightIn(
                                        max = (LocalConfiguration.current.screenHeightDp * 0.84f).dp,
                                    )
                                    else -> Modifier
                                },
                            )
                            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    }
                )
                .background(areaColor)
                // 键盘弹起时 bottomSpace（默认 92dp，给浮起面板下方的底栏让位）就成了纯空白：
                // 底栏已经被键盘盖住，键盘自己已经把高度垫在下面了。
                .padding(bottom = if (imeOnScreen()) 0.dp else bottomSpace)
                // 键盘上沿 / 导航栏**取并集，不相加**。原来是 `.imePadding()` +
                // `.navigationBarsPadding()` 两条各垫一次：键盘和导航栏同时报 bottom inset 时
                // （vivo 上到手势导航、键盘弹出时导航栏 inset 仍在）输入框下面就会多出一条
                // 导航栏高的空白 —— 就是念澄圈出来的那块（0.24.25 真机截图）。
                // 并集只留其中较大的那个，键盘在就贴键盘上沿，键盘收就贴导航栏。
                .windowInsetsPadding(
                    WindowInsets.ime.union(WindowInsets.navigationBars),
                ),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    color = Color.White,
                    fontSize = 15.sp,
                    textAlign = if (side) androidx.compose.ui.text.style.TextAlign.Center else null,
                    modifier = if (side) Modifier.weight(1f) else Modifier,
                )
                if (!side) Spacer(Modifier.weight(1f))
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, null, tint = Color(0xFF9AA0A6), modifier = Modifier.size(18.dp))
                }
            }
            if (scrollable) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) { content() }
            } else {
                content()
            }
        }
    }
}

/**
 * 键盘是不是在屏上（ime inset 底部大于 0）。用来做「面板与键盘互斥」和「键盘在时不留底栏空隙」。
 *
 * 面板外壳与评论输入框（`CommentsPanel.kt`）都要用，所以是 internal。
 */
@Composable
internal fun imeOnScreen(): Boolean =
    androidx.compose.foundation.layout.WindowInsets.ime
        .getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
