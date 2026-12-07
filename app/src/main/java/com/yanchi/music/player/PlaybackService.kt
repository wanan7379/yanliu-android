package com.yanchi.music.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.yanchi.music.MainActivity
import com.yanchi.music.R

/**
 * 播放服务：除了 ExoPlayer 与 MediaSession，还负责系统播放卡片（通知栏 / 锁屏 / 蓝牙 AVRCP）。
 * 通知内容与按钮由 Media3 的 MediaSession 自动同步，点击通知回到 App。
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this).setDataSourceFactory(PlaybackHeaders.createHttpFactory())
            )
            .build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            // 切歌/暂停后保持前台播放，避免息屏被系统回收
            setHandleAudioBecomingNoisy(true)
            // 关键：后台/息屏时保持 CPU 与网络唤醒，否则会因休眠断流
            setWakeMode(C.WAKE_MODE_NETWORK)
        }

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // 用队列感知包装器接管 MediaSession：通知卡/蓝牙的「下一首」「上一首」才有按钮，
        // 且点击后交给 ViewModel 的解析链路，而不是让 ExoPlayer 播占位项
        val queueAwarePlayer = QueueAwarePlayer(
            player = player,
            snapshot = { PlayQueueState.songs to PlayQueueState.index },
            onNext = { PlayQueueState.onNext?.invoke() },
            onPrev = { PlayQueueState.onPrev?.invoke() },
        )

        session = MediaSession.Builder(this, queueAwarePlayer)
            .setSessionActivity(sessionActivity)
            .build()

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.playback_channel_name)
                .setChannelId(NOTIFICATION_CHANNEL_ID)
                .setNotificationId(NOTIFICATION_ID)
                .build(),
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "yanting_playback"
        const val NOTIFICATION_ID = 2001
    }
}
