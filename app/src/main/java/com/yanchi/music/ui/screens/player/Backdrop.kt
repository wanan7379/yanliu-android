package com.yanchi.music.ui.screens.player

import android.content.res.Configuration
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import android.content.ContextWrapper
import android.content.Context
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.core.lyrics.LrcParser
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.ui.theme.Palette
import com.yanchi.music.ui.components.verticalSwipeSwitch
import com.yanchi.music.ui.theme.PlayerPalette

internal fun coverTint(bmp: android.graphics.Bitmap): Color? {
    return runCatching {
        val w = 12
        val h = 12
        val small = android.graphics.Bitmap.createScaledBitmap(bmp, w, h, true)
        var r = 0f
        var g = 0f
        var b = 0f
        var n = 0
        for (y in 0 until h) for (x in 0 until w) {
            val c = small.getPixel(x, y)
            if (android.graphics.Color.alpha(c) < 40) continue
            r += android.graphics.Color.red(c)
            g += android.graphics.Color.green(c)
            b += android.graphics.Color.blue(c)
            n++
        }
        if (n == 0) return@runCatching null
        val rr = r / n / 255f
        val gg = g / n / 255f
        val bb = b / n / 255f
        // 压暗到 0.4 倍并往灰里拉一点：纯封面色直接铺底会艳得刺眼，字压不住
        val k = 0.40f
        val gray = (rr + gg + bb) / 3f
        Color(
            red = rr * k + gray * 0.12f,
            green = gg * k + gray * 0.12f,
            blue = bb * k + gray * 0.12f,
        )
    }.getOrNull()
}

@Composable
internal fun rememberCoverTint(url: String?): Color? {
    val context = coil3.compose.LocalPlatformContext.current
    var tint by remember(url) { mutableStateOf<Color?>(null) }
    LaunchedEffect(url) {
        tint = null
        if (url.isNullOrBlank()) return@LaunchedEffect
        val loader = coil3.SingletonImageLoader.get(context)
        val req = coil3.request.ImageRequest.Builder(context)
            .data(url)
            .build()
        val res = runCatching { loader.execute(req) }.getOrNull()
        val img = (res as? coil3.request.SuccessResult)?.image
        val raw = (img as? coil3.BitmapImage)?.bitmap ?: (img as? coil3.DrawableImage)?.drawable
            ?.let { d ->
                if (d is android.graphics.drawable.BitmapDrawable) d.bitmap else null
            }
        // 硬件位图读不了像素，转一份软件位图再采样
        val bmp = raw?.let { b ->
            if (b.config != android.graphics.Bitmap.Config.ARGB_8888 || b.isMutable) b
            else runCatching { b.copy(android.graphics.Bitmap.Config.ARGB_8888, false) }.getOrNull()
        }
        if (bmp != null) tint = coverTint(bmp)
    }
    return tint
}

@Composable
internal fun PlayerBackdrop(song: Song, cover: String? = null) {
    AsyncImage(
        model = cover ?: song.coverUrl,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alpha = 0.38f,
        modifier = Modifier.fillMaxSize().blur(80.dp),
    )
    // 随封面变的色晕：换歌时 1.2 秒过渡过去，不是硬切
    val tintRaw = rememberCoverTint(cover ?: song.coverUrl)
    val tint by animateColorAsState(
        targetValue = tintRaw ?: Color.Transparent,
        animationSpec = tween(durationMillis = 1_200),
        label = "coverTint",
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        tint.copy(alpha = 0.86f),
                        tint.copy(alpha = 0.42f),
                        PlayerPalette.Base,
                    )
                )
            )
    )
    // 会流动的色雾：两团从封面取色的径向光，一个 18 秒一个 26 秒，反向漂，
    // 像呼吸一样慢慢推上去又落回来（Coda 那种「随音乐流」的底子）。不做随节拍律动，
    // 因为节拍得靠音频幅度，现有链路拿不到，硬编一个节拍反而假。
    val flow = rememberInfiniteTransition(label = "backdrop-flow")
    val t1 by flow.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "t1",
    )
    val t2 by flow.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 26_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "t2",
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithContent {
                drawContent()
                val c1 = androidx.compose.ui.geometry.Offset(
                    size.width * (0.18f + 0.22f * t1),
                    size.height * (0.22f + 0.12f * t2),
                )
                val r1 = size.minDimension * (0.62f + 0.10f * t2)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(tint.copy(alpha = 0.34f), Color.Transparent),
                        center = c1,
                        radius = r1,
                    ),
                    radius = r1,
                    center = c1,
                )
                val c2 = androidx.compose.ui.geometry.Offset(
                    size.width * (0.86f - 0.24f * t2),
                    size.height * (0.72f - 0.18f * t1),
                )
                val r2 = size.minDimension * (0.55f + 0.14f * t1)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(tint.copy(alpha = 0.26f), Color.Transparent),
                        center = c2,
                        radius = r2,
                    ),
                    radius = r2,
                    center = c2,
                )
            },
    )
    // 再压一层暗色，保证白字对比度：色晕只当氛围，不当底色
    Box(
        modifier = Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(
                    Color.Black.copy(alpha = 0.28f),
                    PlayerPalette.Base.copy(alpha = 0.72f),
                    PlayerPalette.Base,
                )
            )
        )
    )
}

/* ---------------- 竖屏：歌词页 ---------------- */

