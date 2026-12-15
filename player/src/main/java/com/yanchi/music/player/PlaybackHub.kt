package com.yanchi.music.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.yanchi.music.core.bus.Bus
import com.yanchi.music.core.bus.PlayerCommand
import com.yanchi.music.core.bus.PlayerSnapshot
import com.yanchi.music.core.bus.Topic
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 播放中枢（总线上的 `player` 域一侧）。
 *
 * 页面不再各自对着 ExoPlayer 发命令，只 `attach` 一个实例当「当前主机」，
 * 然后 publish `player/command`；中枢执行完把 `player/state` 发回总线。
 *
 * 0.15.0 只收口命令与状态；**实例所有权还在页面手里**，feed 与全屏仍是两个 player，
 * 只有一个处于 attached。真正合成单实例是 0.15.1 的事（清单 B0）。
 */
object PlaybackHub {

    private var host: ExoPlayer? = null
    private var hostId: String? = null
    private var speed = 1f
    private var ticker: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlayerSnapshot())
    val state: StateFlow<PlayerSnapshot> = _state.asStateFlow()

    init {
        // 命令订阅活到进程结束；bus 的订阅者计数就是「中枢 1 个」
        Bus.subscribe(Topic.PLAYER_COMMAND) { msg ->
            val cmd = msg.payload as? PlayerCommand ?: return@subscribe
            when (cmd) {
                PlayerCommand.Toggle -> toggle()
                PlayerCommand.Play -> play()
                PlayerCommand.Pause -> pause()
                is PlayerCommand.Seek -> seekTo(cmd.ms)
                is PlayerCommand.Speed -> setSpeed(cmd.x)
            }
        }
    }

    fun attach(player: ExoPlayer, id: String?) {
        host = player
        hostId = id
        speed = player.playbackParameters.speed
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                publishNow()
                delay(500)
            }
        }
        YLog.i("hub", "attach $id，开始发 player/state")
    }

    fun detach(player: ExoPlayer) {
        if (host !== player) return
        ticker?.cancel()
        ticker = null
        host = null
        hostId = null
        _state.value = PlayerSnapshot()
    }

    fun current(): ExoPlayer? = host

    fun snapshot(): PlayerSnapshot = host?.let { snapshotOf(it) } ?: _state.value

    fun play() {
        host?.playWhenReady = true
        publishNow()
    }

    fun pause() {
        host?.pause()
        publishNow()
    }

    fun toggle() {
        val p = host ?: return
        if (p.isPlaying) pause() else play()
    }

    fun seekTo(ms: Long) {
        host?.seekTo(ms.coerceAtLeast(0L))
        publishNow()
    }

    fun setSpeed(x: Float) {
        speed = x
        host?.setPlaybackSpeed(x)
        publishNow()
    }

    fun getSpeed(): Float = speed
    // ── 只读口（B0）──────────────────────────────────────────────
    // 页面不再对着 ExoPlayer 读状态：要位置/时长/缓冲/播放态，一律问中枢。
    // 这些都是即时读 host，不建对象，供手势判定与弹幕按帧调度用；
    // 需要「一次拿齐」的场合用 snapshot()。
    fun position(): Long = host?.currentPosition?.coerceAtLeast(0L) ?: 0L

    /** 原样返回（`C.TIME_UNSET` 不在这里抹掉），由调用处按自己的语义判 */
    fun duration(): Long = host?.duration ?: 0L

    fun buffered(): Long = host?.bufferedPosition?.coerceAtLeast(0L) ?: 0L

    fun playbackState(): Int = host?.playbackState ?: Player.STATE_IDLE

    fun isPlaying(): Boolean = host?.isPlaying == true

    fun isLoadingNow(): Boolean = host?.isLoading == true

    fun mediaItemCount(): Int = host?.mediaItemCount ?: 0



    private fun publishNow() {
        val p = host ?: return
        val snap = snapshotOf(p)
        _state.value = snap
        Bus.publish(Topic.PLAYER_STATE, snap, retain = false, from = "hub")
    }

    private fun snapshotOf(p: ExoPlayer): PlayerSnapshot = PlayerSnapshot(
        positionMs = p.currentPosition.coerceAtLeast(0L),
        durationMs = p.duration.takeIf { it > 0L } ?: 0L,
        playbackState = p.playbackState,
        isPlaying = p.isPlaying,
        isLoading = p.isLoading,
        bufferedMs = p.bufferedPosition.coerceAtLeast(0L),
        sourceId = hostId,
    )

    @Suppress("unused")
    private fun idleState() = Player.STATE_IDLE
}
