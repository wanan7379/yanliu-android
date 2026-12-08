package com.yanchi.music.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** 取自官网播放器的底色与强调色，收成单一强调色，去掉多余的蓝/绿/粉 */
object Palette {
    val Amber = Color(0xFFF5C84C)
    val AmberDeep = Color(0xFFD9A62E)
    val Ink = Color(0xFF02030A)
    val InkElevated = Color(0xFF0B0D16)
    val InkCard = Color(0xFF141726)
    val TextMain = Color(0xFFF5F6FF)
    val TextSub = Color(0xFF9AA0C0)
    val Mist = Color(0xFFFAF7EF)
    val MistCard = Color(0xFFFFFFFF)
    val MistTextMain = Color(0xFF15161C)
    val MistTextSub = Color(0xFF6B6F80)
}

/** 播放页固定走沉浸式深色，不跟随系统浅色主题（与汽水音乐一致） */
object PlayerPalette {
    val Base = Color(0xFF07080F)
    val BaseTop = Color(0xFF141520)
    val TextPrimary = Color(0xFFF6F7FB)
    val TextSecondary = Color(0xFF9298AB)
    val TextTertiary = Color(0xFF5D6274)
    val Hairline = Color(0xFF2A2D3A)
    val Card = Color(0xFF11131C)
}

private val DarkScheme = darkColorScheme(
    primary = Palette.Amber,
    onPrimary = Color(0xFF1A1500),
    primaryContainer = Color(0xFF3A3013),
    onPrimaryContainer = Palette.Amber,
    background = Palette.Ink,
    onBackground = Palette.TextMain,
    surface = Palette.InkElevated,
    onSurface = Palette.TextMain,
    surfaceVariant = Palette.InkCard,
    onSurfaceVariant = Palette.TextSub,
    outline = Color(0xFF2A2E42),
)

private val LightScheme = lightColorScheme(
    primary = Palette.AmberDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFEFC2),
    onPrimaryContainer = Color(0xFF3A2A00),
    background = Palette.Mist,
    onBackground = Palette.MistTextMain,
    surface = Palette.MistCard,
    onSurface = Palette.MistTextMain,
    surfaceVariant = Color(0xFFF1EEE5),
    onSurfaceVariant = Palette.MistTextSub,
    outline = Color(0xFFDDD8CB),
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

@Composable
fun YanTingTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = AppTypography,
        content = content,
    )
}
