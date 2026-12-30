package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.material.icons.rounded.Send
import com.yanchi.music.data.model.DanmakuSendResult
import com.yanchi.music.data.social.insertEmote
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.theme.Palette
import com.yanchi.music.data.live.LiveHub
import com.yanchi.music.data.model.LiveDanmaku
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.ui.text.EmoteText

/**
 * 直播弹幕层：左下角从下往上滚。
 *
 * 形态选择（不做成「顶上飘过的独立轨道」）：直播弹幕没有时间轴，一条一条按真实到达顺序来，
 * 做成 B 站移动端那种「底部往上顶」的留言区，读起来最省事 —— 也符合念澄说的
 * 「房间 → 弹幕列表 → 界面上从下往上滚」。
 *
 * 只留最近 8 条：再多就把画面盖死了。新的一条进来，最上面那条挤出去，看起来就是往上滚。
 */
@Composable
internal fun LiveDanmakuLayer(
    feed: kotlinx.coroutines.flow.Flow<LiveDanmaku>?,
    echo: SnapshotStateList<LiveDanmaku>,
    bottomInset: androidx.compose.ui.unit.Dp = 16.dp,
    emotes: Map<String, com.yanchi.music.data.model.LiveEmoticon> = emptyMap(),
) {
    if (feed == null) return
    val lines = remember(feed) { mutableStateListOf<LiveDanmaku>() }
    LaunchedEffect(feed) {
        lines.clear()
        feed.collect { d ->
            // 自己刚发的那条被 WS 广播回来了：把本地回显的那一条摘掉，用带真实昵称的这条替上。
            // 不这么做就会出现「同一句连着两条」，用户以为发重了。
            val i = echo.indexOfFirst { it.text == d.text }
            if (i >= 0) echo.removeAt(i)
            lines.add(d)
            while (lines.size > 8) lines.removeAt(0)
        }
    }
    // 回显的那几条永远排在最后（它们是最新的），总数仍受 8 条上限约束
    val shown = (lines + echo).takeLast(8)
    if (shown.isEmpty()) return
    Box(
        Modifier.fillMaxSize()
            .padding(start = 12.dp, end = 64.dp, bottom = bottomInset),
        contentAlignment = Alignment.BottomStart,
    ) {
        Column(
            modifier = Modifier.animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            shown.forEach { d ->
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x66000000))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (d.user.isNotBlank()) {
                        Text(
                            d.user, color = Color(0xFFFFB48A), fontSize = 12.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 80.dp),
                        )
                        Text("：", color = Color(0xFFD6D6DA), fontSize = 12.sp)
                    }
                    // 别人的弹幕里 `[大笑]` 这种是**平台表情占位**，不是文字：
                    // 拉到表情表就换成图，没拉到才照原样显示方括号。
                    DanmakuRichText(text = d.text, emotes = emotes)
                }
            }
        }
    }
}

/**
 * 弹幕正文：把 `[大笑]`／`[dog]` 这类平台表情码换成真图，其余照原样。
 *
 * 直接复用评论那套 [EmoteText]：这套 Compose（ui-text 1.8.2）的 `AnnotatedString.Builder`
 * 已没有 `appendInlineContent`（`EmoteText` 文件头有 javap 结论），行内图只能按「文字段/表情段」
 * 切开排。这里只把「码 → 图 URL」的表交给它，别的判断都在它里面。
 */
@Composable
private fun DanmakuRichText(
    text: String,
    emotes: Map<String, com.yanchi.music.data.model.LiveEmoticon>,
) {
    val urls = remember(emotes) {
        emotes.mapValues { it.value.url }
    }
    EmoteText(
        text = text,
        emotes = urls,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = Color.White,
        modifier = Modifier.widthIn(max = 260.dp),
    )
}

/**
 * 直播弹幕输入条。**只在源说 `danmakuSendable` 时才挂**（现在只有 B 站）。
 *
 * 几条取舍：
 * - 表情**分两档**：拉到平台表情（B 站 `GetEmoticons`，按房间）就铺图片表情，整条只发一个时
 *   走 `dm_type=1` + `emoticon_unique`；拉不到（没登录 / 网络不通 / 非 B 站）退回 Unicode 码表，
 *   不至于因为一个附加能力把输入条整个弄坏。
 * - 字数上限**由源给**（[LiveHub.danmakuMaxLen]，B 站 100），按 `codePointCount` 卡，
 *   不是 `length` —— emoji 是代理对，用 `length` 会让「100 个字」变成 50 个 emoji。
 * - 发送中禁用按钮；失败把源翻好的那句人话直接显示在输入条上方，不做「发送失败」这种糊涂话。
 */
@Composable
internal fun DanmakuComposer(
    room: LiveRoom,
    /** 平台表情（已按房间拉好）。空表 = 只用 Unicode 码表 */
    emotes: List<com.yanchi.music.data.model.LiveEmoticon> = emptyList(),
    onSent: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** 输入中要告诉页面：别在这时候把控件收掉 */
    onFocusChange: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var tv by remember(room.id) { mutableStateOf(TextFieldValue("")) }
    var sending by remember(room.id) { mutableStateOf(false) }
    var err by remember(room.id) { mutableStateOf<String?>(null) }
    var emojiOpen by remember(room.id) { mutableStateOf(false) }
    val used = tv.text.codePointCount(0, tv.text.length)
    val maxLen = remember(room.id) { LiveHub.danmakuMaxLen(room) }.takeIf { it > 0 } ?: 100

    fun send() {
        if (sending) return
        val text = tv.text.trim()
        if (text.isEmpty()) {
            err = "说点什么再发"
            return
        }
        sending = true
        err = null
        scope.launch {
            val r = runCatching { LiveHub.sendDanmaku(room, text) }.getOrNull()
                ?: DanmakuSendResult.Failed("发送出错")
            sending = false
            when (r) {
                DanmakuSendResult.Ok -> {
                    onSent(text)
                    tv = TextFieldValue("")
                    emojiOpen = false
                    focus.clearFocus()
                }
                is DanmakuSendResult.Failed -> err = r.message
                DanmakuSendResult.Unsupported -> err = "这个源不支持发弹幕"
            }
        }
    }

    Column(
        modifier
            .fillMaxWidth()
            // 键盘 + 系统手势条取「两者中较高的那个」。
            // 以前只有 imePadding()：不弹键盘时它给 0，输入条整个贴在手势条上，
            // 竖屏直播间里最下面那行字正好在小白条位置（真机截图 3/5/7 都是这样）
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xCC101012))
            .padding(8.dp),
    ) {
        if (err != null) {
            Text(err!!, color = Color(0xFFFF9A5A), fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 表情入口以前是一个「🙂」字符：字号一大就像正文里的表情符号，看不出是按钮；
            // 现在用图标 + 打开时点亮，跟旁边输入框是一套控件的样子
            Icon(
                Icons.Rounded.EmojiEmotions,
                contentDescription = if (emojiOpen) "收起表情" else "弹幕表情",
                tint = if (emojiOpen) Palette.Amber else Color(0xFFD6D6DA),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { emojiOpen = !emojiOpen }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .size(22.dp),
            )
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x33FFFFFF))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (tv.text.isEmpty()) {
                    Text("说点什么…", color = Color(0xFF8A8A92), fontSize = 13.sp, maxLines = 1)
                }
                BasicTextField(
                    value = tv,
                    onValueChange = { v ->
                        // 超长直接不接收这一次输入，别让用户先打上去再被截断
                        if (v.text.codePointCount(0, v.text.length) <= maxLen) tv = v
                    },
                    textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                    cursorBrush = SolidColor(Color(0xFFFF6A1A)),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    modifier = Modifier.fillMaxWidth()
                        .onFocusChanged { onFocusChange(it.isFocused) },
                )
            }
            Text(
                "$used/$maxLen",
                color = Color(0xFF8A8A92), fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            IconButton(onClick = { send() }, enabled = !sending, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Rounded.Send, "发送",
                    tint = if (sending) Color(0x55FFFFFF) else Color(0xFFFF6A1A),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (emojiOpen) {
            fun pick(code: String) {
                val r = insertEmote(tv.text, tv.selection.start, tv.selection.end, code, maxLen) ?: return
                val (t, pos) = r
                if (t.codePointCount(0, t.length) <= maxLen) tv = TextFieldValue(t, TextRange(pos))
            }
            if (emotes.isNotEmpty()) {
                // 平台表情：**全部铺出来并可上下滑**。
                // 以前是 `chunked(8).take(3)` 最多 24 个 —— B 站实测 82 个，等于四分之三的表情
                // 用户永远点不到，还以为「就这么点」。
                //
                // 每行几个**按可用宽度算**（2026-12-30 念澄：「先把表情留白移除掉」）。
                // 原来是写死 `chunked(8)`：8 格 × 28dp + 7 × 4dp = 252dp，竖屏 361dp 宽时右边空
                // 100 多 dp，横屏 800dp 宽时右边空掉一半，面板背景却铺到全宽 —— 看着就是一大片
                // 半透明空板。现在按 maxWidth 反推列数，铺满为止；格宽也随屏宽略放大，横屏不显得稀。
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    val cell = if (maxWidth >= 600.dp) 36.dp else 28.dp
                    val gap = 4.dp
                    // 能放下几格：(宽 + 间距) / (格 + 间距) 向下取整
                    val cols = (((maxWidth + gap) / (cell + gap)).toInt()).coerceIn(4, 16)
                    // 高度也按屏宽放宽：横屏一屏多铺两排，少滚一次
                    val maxRows = if (maxHeight >= 512.dp) 6 else 4
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(max = (cell + gap) * maxRows)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        emotes.chunked(cols).forEach { line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                line.forEach { e ->
                                    // 加载/失败都留一个浅底的框：CDN 挂的时候整片空白最容易被当成
                                    // 「表情面板坏了」，有框至少能看出这里本来有东西，失败的那格显示个点
                                    Box(
                                        Modifier
                                            .size(cell)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0x1FFFFFFF))
                                            .clickable { pick(e.code) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        coil3.compose.SubcomposeAsyncImage(
                                            model = e.url,
                                            contentDescription = e.code,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize().padding(2.dp),
                                            loading = {
                                                Box(
                                                    Modifier.fillMaxSize()
                                                        .background(Color(0x0FFFFFFF)),
                                                )
                                            },
                                            error = {
                                                Text("·", color = Color(0x66FFFFFF), fontSize = 14.sp)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // 没有平台表情包时退回 Unicode 码表。
                // 列数同样按可用宽度算 —— 写死 6 个时横屏右边会空掉一大半，跟平台表情一个毛病。
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    val perCell = 34.dp   // 18sp 字 + 左右 4dp 内边距，估一格 34dp
                    val cols = (((maxWidth + 2.dp) / perCell).toInt()).coerceIn(4, 16)
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (line in DANMAKU_EMOJI.chunked(cols)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                for (e in line) {
                                    Text(
                                        e, fontSize = 18.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { pick(e) }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 直播弹幕能用的表情：只有 Unicode 码表，B 站直播没有弹幕表情包接口 */
private val DANMAKU_EMOJI = listOf(
    "😂", "👍", "❤️", "🔥", "😭", "😅", "🤔", "🎉", "😡", "🐶", "🍺", "💤",
)
