package com.yanchi.music.ui.screens

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.theme.Palette
import kotlin.math.abs

/**
 * MV 播放页用的小控件。
 *
 * 从 `MvPlayerScreen` 挪出来的：这些跟「这一页怎么摆」无关，是到处能用的零件。
 * 原来都在主文件尾部，占了 85 行，而主文件真正该被读的只有那个 Composable。
 */

/**
 * 两侧的亮度/音量控件：图标和百分比常驻，在它身上上下滑就调值。
 *
 * 以前整屏有一层 MediaGestureLayer，左右边缘竖滑改亮度/音量；那样会跟「点画面暂停、
 * 上下滑翻页、横向拖动 seek」抢手势。现在只让这两个图标自己接手势，屏幕中间保持干净。
 */
@Composable
internal fun EdgeDrag(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    name: String,
    percent: Int,
    modifier: Modifier = Modifier,
    /** 每次位移给出的比例（正数 = 往右/上滑动带来的增量） */
    onDelta: (Float) -> Unit,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
        .let { with(density) { it.dp.toPx() } }
    Column(
        modifier
            .width(58.dp)
            .pointerInput(screenH) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var lastY = down.position.y
                    var moved = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val dy = ch.position.y - lastY
                        lastY = ch.position.y
                        if (!moved && abs(ch.position.y - down.position.y) > 12f) moved = true
                        if (moved) {
                            onDelta(-dy / screenH * 1.2f)
                            ch.consume()
                        }
                    }
                }
            }
            .clip(RoundedCornerShape(50))
            .background(Color(0x33000000))
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, "$name 上下滑", tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(4.dp))
        Text("$name $percent%", color = Color.White.copy(alpha = 0.7f), fontSize = 9.sp)
    }
}

/** 底栏/顶栏那种胶囊按钮：一个图标加一行字，`active` 时整颗变橙 */
@Composable
internal fun ActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) Palette.Amber else Color(0x66000000))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}

/** 1.0 -> "1"、1.25 -> "1.25" */
internal fun trimSpeed(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString().trimEnd('0')

/** Compose 的 LocalContext 可能被包一层，找真正的 Activity 才能改方向 */
internal fun Context.findActivity(): android.app.Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is android.app.Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
