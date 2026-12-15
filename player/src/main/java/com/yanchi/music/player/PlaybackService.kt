package com.yanchi.music.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.common.util.UnstableApi
import com.yanchi.music.core.log.YLog

/**
 * 播放服务：除了 ExoPlayer 与 MediaSession，还负责系统播放卡片（通知栏 / 锁屏 / 蓝牙 AVRCP）。
 * 通知内容与按钮由 Media3 的 MediaSession 自动同步，点击通知回到 App。
 */
@UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                // DefaultDataSource 会按 scheme 分发：http(s) 走 OkHttp（带 Referer/UA），
                // file:// 与 content:// 走本地文件/ContentProvider —— 否则本地歌会报网络连接失败
                DefaultMediaSourceFactory(this).setDataSourceFactory(
                    DefaultDataSource.Factory(this, PlaybackHeaders.createHttpFactory())
                )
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

        // 播放侧日志：错误按 error 记（真机黑屏无声、403、证书过期都能在这里读到原因）
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                YLog.e("player", "ExoPlayer 错误 ${error.errorCodeName}: ${error.message}", error)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                val name = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "$playbackState"
                }
                YLog.i("player", "state=$name")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                YLog.i("player", "isPlaying=$isPlaying")
            }
        })

        // 不写死 MainActivity 类名：播放服务现在在独立模块里，不能反向依赖 app 模块。
        // 用启动 intent 拿回来，App 改入口也不用动这里。
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(Intent.ACTION_MAIN).setPackage(packageName)
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // 用队列感知包装器接管 MediaSession：通知卡/蓝牙的「下一首」「上一首」才有按钮，
        // 且点击后交给 ViewModel 的解析链路，而不是让 ExoPlayer 播占位项
        val queueAwarePlayer = QueueAwarePlayer(
            appContext = this,
            player = player,
            snapshot = { PlayQueueState.songs to PlayQueueState.index },
            onNext = { PlayQueueState.onNext?.invoke() },
            onPrev = { PlayQueueState.onPrev?.invoke() },
        )

        session = MediaSession.Builder(this, queueAwarePlayer)
            .setSessionActivity(sessionActivity)
            .build()

        // 通知交给 Media3 的标准实现：Android 13 起媒体通知由 SystemUI 接管渲染，
        // 自绘的 RemoteViews 会被丢成「普通通知」（结果就是没进度条、也进不了系统媒体卡）。
        // 用默认 Provider 才会带上 MediaStyle + session token，系统卡片才有 seekbar 和封面。
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this))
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
