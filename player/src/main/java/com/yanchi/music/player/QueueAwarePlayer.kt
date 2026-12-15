package com.yanchi.music.player

import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.yanchi.music.data.model.Song

/**
 * 让播放器对外「看起来有整条队列」。
 *
 * 背景：ExoPlayer 里同一时刻只有一条 MediaItem（每条直链都是实时解析出来的，不可能预取整个队列），
 * 而系统通知卡 / 蓝牙 / 锁屏的「下一首」按钮，取决于 MediaSession 的 availableCommands 与 timeline 里
 * 是否存在下一条。单条 media item 时 next 不可用，通知卡就只剩「上一首」和「暂停」。
 *
 * 做法：用队列的真实歌曲信息构造一份展示用的 playlist（只带元数据，不带真实 URI），
 * 并把 SEEK_TO_NEXT / SEEK_TO_PREVIOUS 命令声明为可用；用户点「下一首」时
 * 拦下这次 seek，转交给 ViewModel 走正常的解析、换源、播放流程，绝不让 ExoPlayer 去播占位项。
 */
class QueueAwarePlayer(
    private val appContext: android.content.Context,
    player: Player,
    private val snapshot: () -> Pair<List<Song>, Int>,
    private val onNext: () -> Unit,
    private val onPrev: () -> Unit,
) : ForwardingSimpleBasePlayer(player) {

    override fun getState(): State {
        val base = super.getState()
        val (songs, index) = snapshot()
        // 只有一首时不改写，保持默认单曲行为
        if (songs.size <= 1) return base

        val items = songs.map { song ->
            val key = "${song.sourceId}:${song.id}"
            val metadata = MediaMetadata.Builder()
                .setTitle(song.title)
                .setArtist(song.artist)
                .setArtworkUri(
                    com.yanchi.music.core.net.ArtworkCache.cached(appContext, song.coverUrl)
                        ?: song.coverUrl?.takeIf { it.startsWith("file") }?.let { android.net.Uri.parse(it) },
                )
                .build()
            SimpleBasePlayer.MediaItemData.Builder(key)
                .setMediaItem(
                    MediaItem.Builder()
                        .setMediaId(key)
                        .setMediaMetadata(metadata)
                        .build(),
                )
                .setMediaMetadata(metadata)
                .setDurationUs(if (song.durationMs > 0) song.durationMs * 1000 else 0L)
                .setIsSeekable(true)
                .build()
        }

        val commands = base.availableCommands.buildUpon()
            .addAll(
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            )
            .build()

        return base.buildUpon()
            .setPlaylist(items)
            .setCurrentMediaItemIndex(index.coerceIn(0, items.size - 1))
            .setAvailableCommands(commands)
            .build()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            -> onNext()

            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            -> onPrev()

            // 队列索引与底层单曲索引不一致，拖动进度统一按「当前曲」定位
            else -> getPlayer().seekTo(positionMs)
        }
        return Futures.immediateVoidFuture()
    }
}
