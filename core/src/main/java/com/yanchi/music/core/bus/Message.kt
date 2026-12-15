package com.yanchi.music.core.bus

/** 总线只运这个：topic + 强类型 payload + 序号。payload 不许用 Any。 */
data class Msg(
    val topic: String,
    val payload: BusPayload,
    val seq: Long,
    val ts: Long,
    val from: String = "",
)

/** 每个域自己的密封类型，编译期就能穷举。 */
sealed interface BusPayload

/** 播放中枢收的命令。 */
sealed interface PlayerCommand : BusPayload {
    data object Toggle : PlayerCommand
    data object Play : PlayerCommand
    data object Pause : PlayerCommand
    data class Seek(val ms: Long) : PlayerCommand
    data class Speed(val x: Float) : PlayerCommand
}

/** 视频流分页到达：total 是当前累计条数，added 本页新增。 */
data class VideoFeedPayload(
    val total: Int,
    val added: Int,
    val page: Int = 0,
) : BusPayload

/** 直链状态：ready / dead / switch。host 只留域名，别把签名整条丢进总线。 */
data class VideoStreamPayload(
    val videoId: String?,
    val state: String,
    val host: String? = null,
    val label: String? = null,
    val reason: String? = null,
) : BusPayload

/** 播放中枢发出去的状态快照。 */
data class PlayerSnapshot(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackState: Int = 1,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val bufferedMs: Long = 0L,
    val sourceId: String? = null,
) : BusPayload {
    /** 直播流 / 时长未知：`durationMs <= 0` 一律不接横向拖动 */
    val live: Boolean get() = durationMs <= 0L || durationMs == Long.MIN_VALUE
}
