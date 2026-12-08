package com.yanchi.music.player

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import com.google.common.collect.ImmutableList
import com.yanchi.music.MainActivity
import com.yanchi.music.R

/**
 * Media3 默认的通知 Provider 只有「标题 + 3 个按钮」，没有进度。
 * 汽水那套是：封面 + 歌名歌手 + 一条看得见的进度 + 四个按钮（上一首/播放暂停/下一首/关闭）。
 * 这里就是补这个，并且每秒重建一次通知，进度线才会真的走起来。
 */
@UnstableApi
class YanTingNotificationProvider(private val context: Context) : MediaNotification.Provider {

    private val handler = Handler(Looper.getMainLooper())
    private var refresh: Runnable? = null
    private var activeSession: MediaSession? = null
    private var activeFactory: MediaNotification.ActionFactory? = null
    private var activeCallback: MediaNotification.Provider.Callback? = null

    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtons: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        activeSession = mediaSession
        activeFactory = actionFactory
        activeCallback = onNotificationChangedCallback
        val notification = build(mediaSession, actionFactory)
        startRefresh(mediaSession, actionFactory, onNotificationChangedCallback)
        return MediaNotification(PlaybackService.NOTIFICATION_ID, notification)
    }

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: Bundle,
    ): Boolean = false

    override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
        MediaNotification.Provider.NotificationChannelInfo(
            PlaybackService.NOTIFICATION_CHANNEL_ID,
            context.getString(R.string.playback_channel_name),
        )

    private fun startRefresh(
        session: MediaSession,
        factory: MediaNotification.ActionFactory,
        callback: MediaNotification.Provider.Callback,
    ) {
        refresh?.let { handler.removeCallbacks(it) }
        val job = object : Runnable {
            override fun run() {
                val p = session.player
                if (p.mediaItemCount == 0) {
                    handler.postDelayed(this, 5000L)
                    return
                }
                // 不要每秒 notify：系统会把它当刷屏广告直接静音（实测一天被 mute 上千次）。
                // 5 秒一次足够让进度线动起来，画布本身也交给系统按 position+speed 外推。
                runCatching {
                    callback.onNotificationChanged(
                        MediaNotification(PlaybackService.NOTIFICATION_ID, build(session, factory))
                    )
                }
                handler.postDelayed(this, 5000L)
            }
        }
        refresh = job
        handler.postDelayed(job, 5000L)
    }

    private fun build(session: MediaSession, factory: MediaNotification.ActionFactory): Notification {
        val player = session.player
        val md = player.mediaMetadata
        val title = md.title?.toString().orEmpty().ifBlank { "砚听" }
        val artist = md.artist?.toString().orEmpty()
        val duration = player.duration.takeIf { it > 0 } ?: 0L
        val position = player.currentPosition.coerceAtLeast(0L)
            .let { if (duration > 0) it.coerceAtMost(duration) else it }
        val percent = if (duration > 0) ((position * 100) / duration).toInt() else 0
        val playing = player.isPlaying

        val builder = NotificationCompat.Builder(context, PlaybackService.NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_note)
            .setContentTitle(title)
            .setContentText(artist)
            .setSubText(timeText(position) + " / " + timeText(duration))
            .setLargeIcon(artwork(md.artworkData))
            .setColor(0xFFF5C84C.toInt())
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openAppIntent())
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
            .setProgress(100, percent, duration <= 0)

        builder.addAction(
            factory.createMediaAction(
                session,
                IconCompat.createWithResource(context, androidx.media3.session.R.drawable.media3_icon_previous),
                "上一首",
                Player.COMMAND_SEEK_TO_PREVIOUS,
            )
        )
        builder.addAction(
            factory.createMediaAction(
                session,
                IconCompat.createWithResource(
                    context,
                    if (playing) androidx.media3.session.R.drawable.media3_icon_pause
                    else androidx.media3.session.R.drawable.media3_icon_play,
                ),
                if (playing) "暂停" else "播放",
                Player.COMMAND_PLAY_PAUSE,
            )
        )
        builder.addAction(
            factory.createMediaAction(
                session,
                IconCompat.createWithResource(context, androidx.media3.session.R.drawable.media3_icon_next),
                "下一首",
                Player.COMMAND_SEEK_TO_NEXT,
            )
        )
        builder.addAction(
            factory.createMediaAction(
                session,
                IconCompat.createWithResource(context, androidx.media3.session.R.drawable.media3_icon_stop),
                "关闭",
                Player.COMMAND_STOP,
            )
        )
        return builder.build()
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun artwork(data: ByteArray?): Bitmap? {
        if (data == null || data.isEmpty()) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        }.getOrNull()
    }

    private fun timeText(ms: Long): String {
        if (ms <= 0) return "0:00"
        val total = ms / 1000
        val m = total / 60
        val s = total % 60
        return "%d:%02d".format(m, s)
    }
}
