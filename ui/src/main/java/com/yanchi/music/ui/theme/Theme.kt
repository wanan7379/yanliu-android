package com.yanchi.music.ui.theme


import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 0.9.1 起整体走「暗黑 + 橙」，对齐汽水音乐：近黑底、暖橙作唯一强调色。
 * 原来的琥珀黄（#F5C84C）与米白底（#FAF7EF）全部退役；
 * 字段名保留，是为了不用去改上百处引用点，值已经换掉。
 */
object Palette {
    /** 主强调色：汽水那种偏暖的橙 */
    val Amber = Color(0xFFFF6A1A)
    /** 深一档，用于按下态、次级强调 */
    val AmberDeep = Color(0xFFE85A0E)
    /** 浅一档，用于渐变高光与选中底 */
    val AmberSoft = Color(0xFFFF8A3D)

    /** 底色：近黑，不用纯黑，纯黑在 OLED 上会显脏 */
    val Ink = Color(0xFF09090A)
    /** 抬升一层：页面里的大卡、弹层 */
    val InkElevated = Color(0xFF131315)
    /** 再抬一层：卡内的行、输入框 */
    val InkCard = Color(0xFF1B1B1E)

    val TextMain = Color(0xFFFFFFFF)
    val TextSub = Color(0xFF9C9CA4)

    // 原来浅色主题那套米白，现在也压成暗色 —— App 只走暗黑风
    val Mist = Color(0xFF09090A)
    val MistCard = Color(0xFF17171A)
    val MistTextMain = Color(0xFFFFFFFF)
    val MistTextSub = Color(0xFF9C9CA4)
}

/** 播放页固定走沉浸式深色，不跟随系统浅色主题（与汽水音乐一致） */
object PlayerPalette {
    val Base = Color(0xFF060607)
    val BaseTop = Color(0xFF131315)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFF9C9CA4)
    val TextTertiary = Color(0xFF5E5E66)
    val Hairline = Color(0xFF2A2A2E)
    val Card = Color(0xFF161618)
}

private val DarkScheme = darkColorScheme(
    primary = Palette.Amber,
    onPrimary = Color(0xFF1A0D00),
    primaryContainer = Color(0xFF3A1B05),
    onPrimaryContainer = Color(0xFFFFB37A),
    background = Palette.Ink,
    onBackground = Palette.TextMain,
    surface = Palette.InkElevated,
    onSurface = Palette.TextMain,
    surfaceVariant = Palette.InkCard,
    onSurfaceVariant = Palette.TextSub,
    outline = Color(0xFF2C2C31),
    error = Color(0xFFFF6B6B),
)

// 浅色：暖白纸感 + 同一个橙，切换入口在「我的」页
private val LightScheme = lightColorScheme(
    primary = Palette.Amber,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE3D0),
    onPrimaryContainer = Color(0xFF7A2E00),
    background = Color(0xFFFAF7F1),
    onBackground = Color(0xFF17171A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF17171A),
    surfaceVariant = Color(0xFFF2EEE5),
    onSurfaceVariant = Color(0xFF6A6A72),
    outline = Color(0xFFDEDAD0),
    error = Color(0xFFD1433C),
)

private val AppTypography = Typography(
    displaySmall = TextStyle(fontSize = 40.sp, fontWeight = FontWeight.Black, letterSpacing = (-1).sp),
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp),
)

/**
 * 全局默认字色。
 *
 * `MaterialTheme` **只提供 `colorScheme`，不提供 `LocalContentColor`** —— 后者只有 `Surface` 会给。
 * 所以任何直接放在 `Column` / `LazyColumn` / `Box` 里的 `Text` 若没显式写 `color`，
 * 拿到的是 Compose 的兜底值 `Color.Black`：深色底上就是一行看不见的黑字
 * （0.23.1「直播源 · 2 个」那一块就是这么糊掉的，念澄 2026-12-28 的截图）。
 *
 * 这里补一层 `onBackground` 兜底，深色主题给白、浅色主题给深色，两种模式下都读得清。
 * 页面里那些**写死黑底**又依赖兜底字色的地方仍需自己给色 —— 这一层只负责「别默认给黑」。
 */
@Composable
fun YanTingTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    val scheme = if (darkTheme) DarkScheme else LightScheme
    MaterialTheme(
        colorScheme = scheme,
        typography = AppTypography,
    ) {
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
    }
}
