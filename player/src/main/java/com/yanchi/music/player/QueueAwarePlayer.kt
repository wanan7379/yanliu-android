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
 * 让播放器对外「看起来有整条队列」。ExoPlayer 同时只持一条 MediaItem（直链实时解析，无法预取队列），
 * 而通知卡/蓝牙/锁屏的「下一首」取决于 timeline 与 availableCommands 里有没有下一条。
 * 做法：用真实歌曲元数据拼一份展示用 playlist（不带真实 URI），声明 SEEK_TO_NEXT/PREVIOUS 可用；
 * 点击时拦下 seek 转交 ViewModel 走正常解析、换源流程，绝不让 ExoPlayer 播占位项。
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
