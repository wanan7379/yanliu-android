package com.yanchi.music.ui.screens.mv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.theme.Palette
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
/**
 * 播放设置面板：对齐参考图那一列。
 *
 * - 定时关闭：到点暂停
 * - 播放设置：自动连播 / 重播当前 / 播完暂停，单选
 * - 弹幕设置：开关、不透明度、显示区域、字号、速度（都是真生效的参数）
 * - 后台音频：关掉就切后台即停
 * - 后台小窗：系统画中画没接，写「未接入」，不给假开关
 * - 自动旋转：关掉后横竖由手动决定，不再跟着片子转
 */
@Composable
fun VideoSettingsPanel(
    danmakuOn: Boolean,
    danmakuOpacity: Float,
    danmakuArea: Float,
    danmakuSize: Int,
    danmakuSpeed: Int,
    onToggleDanmaku: () -> Unit,
    onOpacity: (Float) -> Unit,
    onArea: (Float) -> Unit,
    onSize: (Int) -> Unit,
    onSpeed: (Int) -> Unit,
    onClose: () -> Unit,
    /** 播放设置（0.16.3 从「我的 → 设置 → 视频播放」搬回播放器里，这里才是调它的地方） */
    timerMin: Int = 0,
    autoNext: Boolean = false,
    repeat: Boolean = false,
    pauseAtEnd: Boolean = false,
    bgAudio: Boolean = true,
    autoRotate: Boolean = true,
    onTimer: (Int) -> Unit = {},
    onEndAction: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> },
    onBgAudio: () -> Unit = {},
    onAutoRotate: (Boolean) -> Unit = {},
    /** 打开总线调试面板（B0）。默认空实现——别的调用处不放这个入口 */
    onOpenBus: () -> Unit = {},
    /** 横屏走右侧抽屉 */
    side: Boolean = false,
) {
    // 这是「设置」，不是「弹幕设置」：上面放播放相关的，弹幕参数放下面一节，
    // 因为不透明度/显示区域/字号还是得对着画面调才看得见。
    // 弹幕那几项折起来：一页平铺在竖屏会把「移动速度」顶到屏幕外（图3 就是这个样子）
    var danmakuOpen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    SheetScaffold(
        title = "设置",
        onClose = onClose,
        side = side,
        scrollable = true,
        // 视频流页底部有一条 App 自己的导航栏，不让出来就被它吃掉最后两行
        bottomSpace = if (side) 0.dp else 92.dp,
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // 横屏时原来面板拉满 2800px，滑块被拉成一条永不匹配的长条；这里限宽居中
            // 滚动交给 SheetScaffold（scrollable = true 已经包了一层 verticalScroll）。
            // 这里再包一层会嵌套打架：内层吃掉手势但不移动，外层永远滚不到下面，
            // 「显示区域」就被裁在屏幕外，点不到等于没做这个功能。
            Column(Modifier.fillMaxWidth().widthIn(max = 520.dp).heightIn(max = 520.dp)) {
                SettingLabel("定时关闭")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("关" to 0, "15" to 15, "30" to 30, "60" to 60).forEach { (label, v) ->
                        SmallChip(label, selected = timerMin == v) { onTimer(v) }
                    }
                }
                SettingLabel("播完怎么办")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallChip("自动连播", selected = autoNext) { onEndAction(true, false, false) }
                    SmallChip("重播当前", selected = repeat) { onEndAction(false, true, false) }
                    SmallChip("播完暂停", selected = pauseAtEnd) { onEndAction(false, false, true) }
                }
                SwitchRow("后台音频", bgAudio, { onBgAudio() })
                SwitchRow("自动旋转", autoRotate, { onAutoRotate(!autoRotate) })
                // 弹幕设置：默认收起，点开才铺开四项，和抖音那种二级入口一致
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { danmakuOpen = !danmakuOpen }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("弹幕设置", color = Color.White, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Text(if (danmakuOpen) "收起" else "展开", color = Color(0xFF9AA0A6), fontSize = 12.sp)
                }
                // 显示区域常显、不塞进折叠：折叠里的项在 540×960 上要滚动才够得着，
                // 而它是「四条里最该被调的那一项」（轨数由它算），滚不到就等于没做
                SettingLabel("显示区域")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("1/4 屏" to 0.25f, "1/2 屏" to 0.5f, "全屏" to 1f).forEach { (label, v) ->
                        SmallChip(label, selected = kotlin.math.abs(danmakuArea - v) < 0.01f) { onArea(v) }
                    }
                }
                if (danmakuOpen) {
                SwitchRow("弹幕", danmakuOn, { onToggleDanmaku() })
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("不透明度", color = Color(0xFFB9BCC2), fontSize = 12.sp, modifier = Modifier.width(64.dp))
                    AmberSlider(
                        value = danmakuOpacity,
                        range = 0.2f..1f,
                        onChange = onOpacity,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(danmakuOpacity * 100).toInt()}%",
                        color = Color(0xFF9AA0A6),
                        fontSize = 11.sp,
                        modifier = Modifier.width(44.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    )
                }
                SettingLabel("字号")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("小" to 0, "适中" to 1, "大" to 2).forEach { (label, v) ->
                        SmallChip(label, selected = danmakuSize == v) { onSize(v) }
                    }
                }
                SettingLabel("移动速度")
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("慢" to 0, "中" to 1, "快" to 2).forEach { (label, v) ->
                        SmallChip(label, selected = danmakuSpeed == v) { onSpeed(v) }
                    }
                }
                }
                Spacer(Modifier.height(10.dp))
                // 调试入口：总线面板是 B0 验收的一半，放在设置最底部，不占播放操作的位置
                SettingLabel("调试")
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenBus() }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("数据总线", color = Color.White, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Text("订阅者 / 最近 200 条", color = Color(0xFF9AA0A6), fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * 自绘滑杆。
 *
 * 原来用 M3 的 Slider：横屏被拉满整屏、thumb 与百分比对不上（截图里 36% 的橙色段只占十分之一个轨道，
 * 末端还挂着一颗停止点），原因是它的轨道宽度按面板宽度算、又受主题的 secondaryContainer 影响。
 * 这里自己量宽度：轨道宽度 - thumb 直径 = 可走范围，thumb 的位置和百分比用同一个 fraction。
 */
@Composable
fun AmberSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fraction = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    BoxWithConstraints(
        modifier.height(32.dp).pointerInput(Unit) {
            detectTapGestures { offset ->
                val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                onChange(range.start + f * (range.endInclusive - range.start))
            }
        }.pointerInput(Unit) {
            detectHorizontalDragGestures { change, _ ->
                val f = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                onChange(range.start + f * (range.endInclusive - range.start))
            }
        },
    ) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val thumbR = with(density) { 8.dp.toPx() }
        val trackH = with(density) { 5.dp.toPx() }
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val usable = (w - thumbR * 2).coerceAtLeast(1f)
            val cx = thumbR + usable * fraction
            val cy = size.height / 2f
            drawRoundRect(
                color = Color(0xFF3C3C44),
                topLeft = Offset(thumbR, cy - trackH / 2),
                size = Size(usable, trackH),
                cornerRadius = CornerRadius(trackH / 2),
            )
            drawRoundRect(
                color = Palette.Amber,
                topLeft = Offset(thumbR, cy - trackH / 2),
                size = Size((cx - thumbR).coerceAtLeast(0f), trackH),
                cornerRadius = CornerRadius(trackH / 2),
            )
            drawCircle(color = Color.White, radius = thumbR, center = Offset(cx, cy))
            drawCircle(color = Palette.Amber, radius = thumbR - 2.5f, center = Offset(cx, cy))
        }
    }
}

@Composable
private fun SettingLabel(text: String) {
    Text(
        text,
        color = Color(0xFF9AA0A6),
        fontSize = 11.sp,
        modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp),
    )
}

@Composable
private fun SmallChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        color = if (selected) Color.White else Color(0xFFB9BCC2),
        fontSize = 12.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Palette.Amber else Color(0x1AFFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: ((Boolean) -> Unit)?, note: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = if (onChange == null) Color(0xFF6F7278) else Color.White, fontSize = 13.sp)
            if (note != null) Text(note, color = Color(0xFF6F7278), fontSize = 10.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = onChange != null)
    }
}
