package com.yanchi.music.ui.screens.mv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.core.bus.Bus
import com.yanchi.music.core.bus.BusPayload
import com.yanchi.music.core.bus.Msg
import com.yanchi.music.core.bus.PlayerCommand
import com.yanchi.music.core.bus.PlayerSnapshot
import com.yanchi.music.core.bus.Topic
import com.yanchi.music.core.bus.VideoFeedPayload
import com.yanchi.music.core.bus.VideoStreamPayload
import com.yanchi.music.ui.theme.Palette
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 总线上的全部 topic（`Topic` 里每一个都要出现在这里，漏了就是面板说谎） */
private val ALL_TOPICS = listOf(
    Topic.PLAYER_COMMAND,
    Topic.PLAYER_STATE,
    Topic.VIDEO_FEED,
    Topic.VIDEO_STREAM,
    Topic.UI_SETTING,
)

/**
 * 总线调试面板（B0 验收的另一半）。
 *
 * 只读不写：订阅者数、retained、最近 200 条消息。总线本来就是同步派发，
 * 这里每 800ms 拉一次快照，不做订阅，免得面板自己也算一个订阅者把数字搅浑。
 */
@Composable
fun BusDebugPanel(
    onClose: () -> Unit,
    side: Boolean = false,
    /** 视频流页有自己的底部导航栏，不让出来最后几行会被压住（设置面板同款 92dp） */
    bottomSpace: androidx.compose.ui.unit.Dp = 0.dp,
) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(800)
            tick++
        }
    }
    SheetScaffold(
        title = "数据总线",
        onClose = onClose,
        side = side,
        fullHeight = true,
        bottomSpace = bottomSpace,
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Text(
                "订阅者 / retained 每 800ms 刷新；消息是最近 200 条，最新在上",
                color = Color(0xFF6F7278),
                fontSize = 11.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            ALL_TOPICS.forEach { t ->
                TopicRow(t, tick)
            }
            Spacer(Modifier.height(10.dp))
            val msgs = remember(tick) { Bus.log() }
            Text(
                "共 ${msgs.size} 条 / 上限 200",
                color = Color(0xFF9AA0A6),
                fontSize = 11.sp,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(msgs.asReversed()) { m -> MsgRow(m) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun TopicRow(topic: String, tick: Int) {
    val subs = remember(tick) { Bus.subscriberCount(topic) }
    val retained = remember(tick) { Bus.retainedOf(topic) != null }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x14FFFFFF))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(topic, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        Text("$subs 订阅", color = if (subs > 0) Palette.Amber else Color(0xFF6F7278), fontSize = 11.sp)
        Spacer(Modifier.width(8.dp))
        Text(
            if (retained) "retained" else "不保留",
            color = if (retained) Color(0xFF62C58A) else Color(0xFF6F7278),
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun MsgRow(m: Msg) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp)) {
        Text(
            "#${m.seq}",
            color = Color(0xFF6F7278),
            fontSize = 10.sp,
            modifier = Modifier.width(44.dp),
        )
        Text(
            TIME_FORMAT.format(Date(m.ts)),
            color = Color(0xFF6F7278),
            fontSize = 10.sp,
            modifier = Modifier.width(66.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                m.topic + if (m.from.isBlank()) "" else " ← ${m.from}",
                color = topicColor(m.topic),
                fontSize = 11.sp,
            )
            Text(
                digest(m.payload),
                color = Color(0xFFB9BCC2),
                fontSize = 10.sp,
                maxLines = 2,
            )
        }
    }
}

private fun topicColor(topic: String): Color = when (topic) {
    Topic.PLAYER_COMMAND -> Color(0xFF8AB4F8)
    Topic.PLAYER_STATE -> Color(0xFF9AA0A6)
    Topic.VIDEO_FEED -> Color(0xFF62C58A)
    Topic.VIDEO_STREAM -> Palette.Amber
    else -> Color(0xFFB9BCC2)
}

/** 一行摘要：只留能判断「这条消息对不对」的字段，别把整条 payload 打印出来 */
private fun digest(p: BusPayload): String = when (p) {
    is PlayerSnapshot ->
        "pos=${p.positionMs} dur=${p.durationMs} state=${p.playbackState} play=${p.isPlaying} buf=${p.bufferedMs}"
    is VideoFeedPayload -> "total=${p.total} +${p.added} page=${p.page}"
    is VideoStreamPayload ->
        "${p.state} ${p.videoId ?: "-"}${p.host?.let { " @$it" } ?: ""}${p.reason?.let { " · $it" } ?: ""}"
    is PlayerCommand.Seek -> "Seek ${p.ms}ms"
    is PlayerCommand.Speed -> "Speed ${p.x}x"
    PlayerCommand.Toggle -> "Toggle"
    PlayerCommand.Play -> "Play"
    PlayerCommand.Pause -> "Pause"
    else -> p::class.simpleName.orEmpty()
}

private val TIME_FORMAT = SimpleDateFormat("HH:mm:ss.SSS", Locale.CHINA)

/**
 * 启动参数直达面板用：`--es yanting_panel bus`。
 *
 * 走 object 而不是 ViewModel —— 调试通道不进业务状态，App 下次启动就该忘掉。
 */
object BusPanelAutoOpen {
    private var pending = false

    fun request() {
        pending = true
    }

    /** 只吃一次：拿到就把标清了，别让后续每个视频页都弹一遍 */
    fun take(): Boolean {
        val v = pending
        pending = false
        return v
    }
}
