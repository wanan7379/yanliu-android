package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yanchi.music.core.lyrics.LyricLine
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.ui.components.verticalSwipeSwitch
import com.yanchi.music.ui.theme.Palette

/**
 * 音乐页：整块按「正在播放的这张专辑」立起来——封面铺底、压暗、大封面卡、
 * 控制行，再接浅色队列卡。
 */
@Composable
fun MusicScreen(
    current: Song?,
    queue: List<Song>,
    queueIndex: Int,
    /** 实际拿到的档位；[selectedQuality] 是用户选的那一档，两者可能不同 */
    quality: com.yanchi.music.data.model.Quality? = null,
    selectedQuality: com.yanchi.music.data.model.Quality? = null,
    /** 音乐页这块标签以前是纯文字、点了没反应，现在点它就能选档 */
    onSelectQuality: (com.yanchi.music.data.model.Quality) -> Unit = {},
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onToggle: () -> Unit,
    onExpand: () -> Unit,
    onPlayIndex: (Int) -> Unit,
    repeatMode: Int = 0,
    onCycleRepeatMode: () -> Unit = {},
    /** 队列来自专辑/歌单时，大封面用它，单曲封面退居其次 */
    queueCover: String? = null,
    queueTitle: String? = null,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    /** 进音乐页自动热歌：0=就绪/未开始 1=正在拉 2=失败 */
    hotState: com.yanchi.music.ui.HotState = com.yanchi.music.ui.HotState.Idle,
    onLoadHot: () -> Unit = {},
    /** 听歌模式：点一格按这个名字拉一队歌 */
    onPlayMode: (String) -> Unit = {},
    /** 热歌被关掉时给一个真入口，点了直接进内容源，而不是只重试一次 */
    onOpenSources: () -> Unit = {},
    /** 歌词：音乐页要像汽水那样在封面下露两行 */
    lyrics: List<LyricLine> = emptyList(),
) {
    var modesOpen by remember { mutableStateOf(false) }
    var qualityOpen by remember { mutableStateOf(false) }
    var queueOpen by remember { mutableStateOf(false) }
    var addTo by remember { mutableStateOf(false) }
    var loadingMode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(loadingMode) {
        if (loadingMode != null) {
            kotlinx.coroutines.delay(8_000)
            loadingMode = null
        }
    }
    LaunchedEffect(queue.size, queueIndex) {
        if (queue.isNotEmpty()) loadingMode = null
    }

    Box(Modifier.fillMaxSize()) {
    if (current == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(10.dp))
            MusicHeader()
            Spacer(Modifier.height(4.dp))
            Text(
                text = when (hotState) {
                    com.yanchi.music.ui.HotState.SourceOff -> "音乐类源一个都没开"
                    com.yanchi.music.ui.HotState.Failed -> "热歌没拉下来"
                    else -> "正在准备今日热歌"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(18.dp))
            ListenModeStrip(
                onOpenAll = { modesOpen = true },
                onPick = { mode ->
                    loadingMode = mode.name
                    onPlayMode(mode.name)
                },
            )
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.surfaceVariant,
                                MaterialTheme.colorScheme.surfaceVariant,
                            )
                        )
                    )
                    .clickable {
                        when (hotState) {
                            com.yanchi.music.ui.HotState.SourceOff -> onOpenSources()
                            com.yanchi.music.ui.HotState.Failed -> onLoadHot()
                            else -> {}
                        }
                    }
                    .padding(horizontal = 20.dp, vertical = 26.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = when (hotState) {
                                com.yanchi.music.ui.HotState.SourceOff -> "去内容源挑一个音乐源 ›"
                                com.yanchi.music.ui.HotState.Failed -> "点这里重试"
                                else -> "热歌榜正在路上"
                            },
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (hotState == com.yanchi.music.ui.HotState.Failed) {
                                "网络或登录态没就绪，点一下重新拉一次热歌榜"
                            } else if (hotState == com.yanchi.music.ui.HotState.SourceOff) {
                                "热歌跟着「音乐主力源」走，一个源都没开就不会自动铺歌。去「内容源」挑一个再回来"
                            } else {
                                "按你的音乐主力源铺一屏，拉下来就直接开播，不用自己去搜"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (hotState != com.yanchi.music.ui.HotState.Failed) {
                        // 只在拉取中显示转圈；失败态不转，免得看着像还在等
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        ModeSheetHost(modesOpen, loadingMode,
            onClose = { modesOpen = false },
            onPick = { mode ->
                modesOpen = false
                loadingMode = mode.name
                onPlayMode(mode.name)
            })
        return
    }

    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val coverModel = queueCover?.takeIf { it.startsWith("http") } ?: current.coverUrl

    // 照汽水那版排：上面标题行 + 听歌模式，中间一整幅方图，下面歌词两行、歌名、歌手，
    // 再往下是极细进度条和控制行。播放列表收到「列表」按钮弹出的面板里，不再常驻半屏。
    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val bg = MaterialTheme.colorScheme.background
        Box {
            if (!current.coverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = current.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.62f,
                    modifier = Modifier.fillMaxWidth().height(380.dp).blur(52.dp),
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(380.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(bg.copy(alpha = 0.42f), bg.copy(alpha = 0.82f), bg)
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                // 标题钉在顶上：下面内容再长、再滚，也不带着「音乐 / 队列 N 首」一起滚走
                MusicHeader(
                    trailing = "队列 ${queue.size} 首",
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                ) {
                Spacer(Modifier.height(4.dp))

                ListenModeStrip(
                    onOpenAll = { modesOpen = true },
                    onPick = { mode ->
                        loadingMode = mode.name
                        onPlayMode(mode.name)
                    },
                )

                Spacer(Modifier.height(16.dp))

                // 一整幅方图，和汽水的模式页一致
                AsyncImage(
                    model = coverModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(238.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .verticalSwipeSwitch(onSwipeUp = onNext, onSwipeDown = onPrev)
                        .clickable(onClick = onExpand),
                )

                Spacer(Modifier.height(12.dp))

                LyricsPeek(lyrics = lyrics, positionMs = positionMs)

                Spacer(Modifier.height(8.dp))

                Text(
                    text = current.title,
                    fontSize = 24.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = current.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!queueTitle.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "来自${queueTitle}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(12.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 本地文件没有档位可切，但也要让人点得到、听得到一句解释
                    com.yanchi.music.ui.components.QualityChip(
                        label = com.yanchi.music.ui.components.qualityChipLabel(quality, selectedQuality),
                        onClick = {
                            com.yanchi.music.core.log.YLog.i(
                                "player",
                                "音乐页点音质（实际=${quality?.label ?: "-"} 已选=${selectedQuality?.label ?: "-"} 源=${current.sourceId}）",
                            )
                            qualityOpen = true
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onCycleRepeatMode, modifier = Modifier.size(38.dp)) {
                        Icon(
                            imageVector = when (repeatMode) {
                                1 -> Icons.Rounded.RepeatOne
                                2 -> Icons.Rounded.Shuffle
                                else -> Icons.Rounded.Repeat
                            },
                            contentDescription = "播放模式",
                            tint = if (repeatMode == 0) {
                                MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f)
                            } else Palette.Amber,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.06f))
                            .clickable { addTo = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlaylistAdd,
                            contentDescription = "加歌单",
                            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.06f))
                            .clickable { queueOpen = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QueueMusic,
                            contentDescription = "播放列表",
                            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.12f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(3.dp)
                            .background(Palette.Amber),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row {
                    Text(
                        text = formatClock(positionMs),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = formatClock(durationMs),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
                    )
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onPrev, modifier = Modifier.size(46.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "上一首",
                            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.82f),
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Palette.Amber),
                        contentAlignment = Alignment.Center,
                    ) {
                        IconButton(onClick = onToggle, modifier = Modifier.size(64.dp)) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    IconButton(onClick = onNext, modifier = Modifier.size(46.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "下一首",
                            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.82f),
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.06f))
                            .clickable(onClick = onExpand),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = "展开播放页",
                            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                }
            }
        }
    }

    if (addTo) {
        val ctx = LocalContext.current
        var newName by remember { mutableStateOf("") }
        val pls = remember(addTo) { com.yanchi.music.data.local.PlaylistStore.all(ctx) }
        AlertDialog(
            onDismissRequest = { addTo = false },
            title = { Text("加到歌单") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (pls.isEmpty()) {
                        Text(
                            "还没有歌单。下面直接建一个，或去「我的」页新建/导入。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    pls.forEach { pl ->
                        Text(
                            "${pl.name}  ·  ${pl.songs.size} 首",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    val ok = com.yanchi.music.data.local.PlaylistStore.addSong(ctx, pl.id, current)
                                    Toast.makeText(ctx, if (ok) "已加到「${pl.name}」" else "这首歌已在「${pl.name}」里", Toast.LENGTH_SHORT).show()
                                    addTo = false
                                }
                                .padding(vertical = 10.dp, horizontal = 6.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("新建歌单名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newName.isNotBlank()) {
                        val pl = com.yanchi.music.data.local.PlaylistStore.create(ctx, newName)
                        com.yanchi.music.data.local.PlaylistStore.addSong(ctx, pl.id, current)
                        Toast.makeText(ctx, "已建「${pl.name}」并加进去", Toast.LENGTH_SHORT).show()
                    }
                    addTo = false
                }) { Text("新建并加入") }
            },
            dismissButton = { TextButton(onClick = { addTo = false }) { Text("取消") } },
        )
    }

    if (queueOpen) {
        QueuePanel(
            queue = queue,
            queueIndex = queueIndex,
            repeatMode = repeatMode,
            onPlayIndex = { i ->
                queueOpen = false
                onPlayIndex(i)
            },
            onCycleRepeatMode = onCycleRepeatMode,
            onClose = { queueOpen = false },
        )
    }

    ModeSheetHost(modesOpen, loadingMode,
        onClose = { modesOpen = false },
        onPick = { mode ->
            modesOpen = false
            loadingMode = mode.name
            onPlayMode(mode.name)
        })
    }

    // 音质弹层挂在函数最外层：它是 Dialog，不参与页面布局，也就不受各分支 return 的影响
    if (qualityOpen) {
        com.yanchi.music.ui.components.QualityPickerDialog(
            sourceId = current?.sourceId ?: "",
            actual = quality,
            selected = selectedQuality,
            onPick = { q ->
                qualityOpen = false
                onSelectQuality(q)
            },
            onDismiss = { qualityOpen = false },
        )
    }
}

private fun formatClock(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

@Composable
private fun QueueRow(index: Int, song: Song, isCurrent: Boolean, onClick: () -> Unit) {
    com.yanchi.music.ui.components.MediaRow(
        title = song.title,
        subtitle = song.artist,
        leading = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isCurrent) {
                    Text("▍", fontSize = 12.sp, color = Palette.Amber, modifier = Modifier.width(16.dp))
                } else {
                    Text(
                        "${index + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.width(16.dp),
                    )
                }
                AsyncImage(
                    model = song.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }
        },
        trailing = {
            Text(
                text = song.durationLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        },
        onClick = onClick,
        titleBold = isCurrent,
        titleColor = if (isCurrent) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
    )
}

/** 面板在「有歌/没歌」两条路径上都要能弹，空态分支是 return 出去的，所以抽出来 */
@Composable
private fun ModeSheetHost(
    modesOpen: Boolean,
    loadingMode: String?,
    onClose: () -> Unit,
    onPick: (ListenMode) -> Unit,
) {
    if (modesOpen) ListenModeSheet(onPick = onPick, onClose = onClose, loadingMode = loadingMode)
}

/**
 * 封面下那两行歌词：正在唱的一行亮，下一行灰。
 * 拿不到歌词就整块不占位，别留一块空白把版面顶下去。
 */
@Composable
private fun LyricsPeek(lyrics: List<LyricLine>, positionMs: Long) {
    if (lyrics.isEmpty()) return
    val idx = lyrics.indexOfLast { it.timeMs <= positionMs }.coerceAtLeast(0)
    val cur = lyrics.getOrNull(idx)?.text.orEmpty().trim()
    val next = lyrics.getOrNull(idx + 1)?.text.orEmpty().trim()
    if (cur.isBlank() && next.isBlank()) return
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = cur,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.92f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (next.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = next,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 播放列表面板：从「列表」按钮弹出来，盖住整页，和听歌模式面板同一套质感 */
@Composable
private fun QueuePanel(
    queue: List<Song>,
    queueIndex: Int,
    repeatMode: Int,
    onPlayIndex: (Int) -> Unit,
    onCycleRepeatMode: () -> Unit,
    onClose: () -> Unit,
) {
    // 列表面板进场：淡入 + 从下往上 8% 距离滑入
    val shown = androidx.compose.runtime.remember {
        androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true }
    }
    androidx.compose.animation.AnimatedVisibility(
        visibleState = shown,
        enter = androidx.compose.animation.fadeIn(
            androidx.compose.animation.core.tween(160)
        ) + androidx.compose.animation.slideInVertically(
            animationSpec = androidx.compose.animation.core.tween(220),
            initialOffsetY = { it / 12 },
        ),
    ) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xF20A0A0B))
            .clickable(onClick = onClose),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "播放列表",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${queue.size} 首 · " + when (repeatMode) {
                            1 -> "单曲循环"
                            2 -> "随机播放"
                            else -> "顺序播放"
                        },
                        fontSize = 12.sp,
                        color = Palette.Amber,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onCycleRepeatMode)
                            .padding(horizontal = 2.dp, vertical = 2.dp),
                    )
                }
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕", fontSize = 15.sp, color = Color.White.copy(alpha = 0.8f))
                }
            }
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(bottom = 30.dp),
            ) {
                itemsIndexed(queue, key = { _, s -> s.sourceId + ":" + s.id }) { index, song ->
                    QueueRow(
                        index = index,
                        song = song,
                        isCurrent = index == queueIndex,
                        onClick = { onPlayIndex(index) },
                    )
                }
            }
        }
    }
    }
}

/**
 * 音乐页的头部标题行。
 *
 * 照汽水那版：标题 22sp 粗体、和下面内容共用同一条 20dp 左边线；右侧附注贴基线。
 * 空态（准备热歌）和播放态（队列 N 首）共用这一个，切换时标题不会上下跳一截。
 */
@Composable
private fun MusicHeader(
    trailing: String? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = "音乐",
            fontSize = 22.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (trailing != null) {
            Spacer(Modifier.weight(1f))
            Text(
                text = trailing,
                fontSize = 12.sp,
                lineHeight = 26.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f),
            )
        }
    }
}
