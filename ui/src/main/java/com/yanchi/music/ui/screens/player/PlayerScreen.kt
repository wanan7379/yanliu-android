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

/**
 * 沉浸式播放页，版式对齐汽水：
 * 竖屏默认是「歌词页」——顶部小封面行 + 满屏滚动歌词 + 左下「横屏播放」；
 * 右上角图标切到「封面页」——大封面底部压当前/下一行歌词 + 歌名品质 + 进度 + 三键；
 * 横屏是「歌词页」的左封面右大字歌词布局。
 */
@Composable
fun PlayerScreen(
    song: Song,
    index: Int,
    total: Int,
    quality: Quality?,
    /** 用户选定的档位；上面的 quality 是实际拿到的档位，两者可能不同 */
    selectedQuality: Quality? = null,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Float) -> Unit,
    onCollapse: () -> Unit,
    lyrics: List<LyricLine> = emptyList(),
    lyricsLoading: Boolean = false,
    isFavorite: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    onRotate: () -> Unit = {},
    onOpenQueue: () -> Unit = {},
    onSelectQuality: (Quality) -> Unit = {},
    repeatMode: Int = 0,
    onCycleRepeatMode: () -> Unit = {},
    /** 队列来自专辑/歌单时的封面：优先显示它，单曲封面退居其次 */
    queueCover: String? = null,
    queueTitle: String? = null,
    /** 一次性提示，比如「没有无损档，已用标准播放」 */
    hint: String? = null,
    modifier: Modifier = Modifier,
) {
    // queueCover 只认真 URL：以前听歌模式把模式名写在封面位，这里会拿到一个不是图的字符串
    val shownCover: String? = queueCover?.takeIf { it.startsWith("http") } ?: song.coverUrl
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var showCover by remember(song.id) { mutableStateOf(true) }
    var qualityPicker by remember { mutableStateOf(false) }
    // 拖进度条时，歌词和时钟要跟着手指走；只在抬手才真 seek，
    // 否则进度条在 3:00、歌词还停在 1:20，看起来就是「打架」
    var dragPreview by remember { mutableStateOf<Long?>(null) }
    val shownMs = dragPreview ?: positionMs

    // 音乐全屏播放页保留状态栏：藏掉之后上面那排时间/电量全没了，
    // 用户找不到"现在几点"，也分不清是不是进了全屏。只把导航栏藏起来，退出时还原。
    val contextNow = LocalContext.current
    val activityRef = remember(contextNow) { contextNow.findActivity() }
    DisposableEffect(Unit) {
        val act = activityRef
        val wic = act?.let {
            androidx.core.view.WindowCompat.getInsetsController(it.window, it.window.decorView)
        }
        wic?.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        wic?.show(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        wic?.hide(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
        onDispose {
            wic?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(PlayerPalette.Base)
            // 上滑下一首、下滑上一首；贴在整个背景上，按钮和滑块各自的手势不受影响
            .verticalSwipeSwitch(onSwipeUp = onNext, onSwipeDown = onPrev),
    ) {
        PlayerBackdrop(song, shownCover)

        // B7：三种版式共用这一份数据 + 一组动作。版式只决定摆放，不再各自挑字段。
        val ui = PlayerUiModel(
            song = song,
            index = index,
            total = total,
            quality = quality,
            isPlaying = isPlaying,
            positionMs = shownMs,
            durationMs = durationMs,
            lyrics = lyrics,
            lyricsLoading = lyricsLoading,
            isFavorite = isFavorite,
            repeatMode = repeatMode,
            cover = shownCover,
            dragging = dragPreview != null,
            hint = hint,
        )
        val actions = PlayerActions(
            toggle = onToggle,
            next = onNext,
            prev = onPrev,
            seek = onSeek,
            preview = { dragPreview = it },
            toggleFavorite = onToggleFavorite,
            collapse = onCollapse,
            rotate = onRotate,
            openQueue = onOpenQueue,
            openQuality = { qualityPicker = true },
            cycleRepeat = onCycleRepeatMode,
            showCover = { showCover = true },
            showLyrics = { showCover = false },
        )

        when {
            landscape -> LandscapePlayer(ui, actions)
            showCover -> CoverPlayer(ui, actions)
            else -> LyricsPlayer(ui, actions)
        }

        if (hint != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Text(
                    text = hint,
                    fontSize = 12.sp,
                    color = Palette.Amber,
                    modifier = Modifier
                        .padding(top = 88.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(PlayerPalette.Card.copy(alpha = 0.92f))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }

        if (qualityPicker) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable { qualityPicker = false },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .width(260.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(PlayerPalette.Card)
                        .clickable(enabled = false) {}
                        .padding(vertical = 10.dp),
                ) {
                    Text(
                        text = if (selectedQuality != null && quality != null && selectedQuality != quality) {
                            "音质 · 已选${selectedQuality.label}，实际${quality.label}"
                        } else {
                            "音质 · 实际${quality?.label ?: "未知"}"
                        },
                        fontSize = 12.sp,
                        color = PlayerPalette.TextTertiary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    // 音质菜单只列「这个源真能给出」的档位。
                    // 原来把不支持的档位也排出来、还打了个勾：源明明给不了臻音，
                    // 勾却停在臻音上，菜单和实际播放自相矛盾（用户截图那一屏）。
                    val srcId = song.sourceId
                    val supportedList = Quality.fallbackChain.filter {
                        com.yanchi.music.core.source.QualityGate.isSupported(srcId, it)
                    }
                    if (supportedList.size <= 1) {
                        Text(
                            text = "该源只支持 ${supportedList.firstOrNull()?.label ?: "标准"}",
                            fontSize = 11.sp,
                            color = PlayerPalette.TextTertiary,
                            modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp),
                        )
                    }
                    supportedList.forEach { q ->
                        val needSpec = com.yanchi.music.core.source.QualityGate.loginSpecNeeded(srcId, q)
                        // 勾打在「实际生效」的那一档上，不是用户点过的那一档
                        val isCurrent = q == (quality ?: selectedQuality)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    qualityPicker = false
                                    onSelectQuality(q)
                                }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                q.label,
                                fontSize = 15.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCurrent) Palette.Amber else PlayerPalette.TextPrimary,
                            )
                            if (needSpec != null) {
                                Text(
                                    text = "需登录${needSpec.displayName}",
                                    fontSize = 10.sp,
                                    color = Palette.Amber.copy(alpha = 0.8f),
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            if (isCurrent) {
                                Icon(
                                    Icons.Rounded.Check,
                                    "当前音质",
                                    tint = Palette.Amber,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 从封面里取一个"这张图的主色"，压暗降饱和后给整页铺底。
 * 不引 Palette 库：缩小到 12x12 采样，跳过透明像素，取平均色再往下压亮度。
 */
