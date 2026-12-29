package com.yanchi.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.yanchi.music.ui.screens.MvPlayerScreen
import com.yanchi.music.ui.screens.player.PlayerScreen
import com.yanchi.music.ui.screens.QueueSheet

/**
 * 播放相关的整屏层：MV 视频页、播放页、队列弹层，以及「接着看？」询问。
 *
 * 这几层都不进覆盖层栈 —— 它们是「播放动作」而不是页面导航，关掉就回原来的列表。
 */
@Composable
internal fun AppPlayerLayers(
    state: UiState,
    actions: AppActions,
    shell: AppShell,
    inPip: Boolean,
) {
    // MV 视频页：不进覆盖层栈，它属于播放动作而不是页面导航 —— 关掉就回原来的列表
    state.playingMv?.let { mv ->
        BackHandler { actions.onCloseMv() }
        Box(Modifier.fillMaxSize().zIndex(4f)) {
            MvPlayerScreen(
                inPip = inPip,
                mv = mv,
                url = if (state.mvUrl.isNullOrBlank()) null else state.mvUrl,
                audioUrl = state.mvAudioUrl,
                headers = state.mvHeaders,
                quality = state.mvQuality,
                variants = state.mvVariants,
                loading = state.mvLoading,
                onClose = actions.onCloseMv,
                onPickQuality = actions.onPickQuality,
                onQualityFailed = actions.onQualityFailed,
                backgroundPlay = state.mvBgAudio,
                onRetryPlay = { actions.onRetryMv(mv) },
                onFailoverPlayback = actions.onFailoverMvPlayback,
                nodes = state.mvNodes,
                onPickNode = actions.onPickMvNode,
                startMs = state.mvStartMs,
                pages = state.mvPages,
                pageIndex = state.mvPage,
                onPickPage = { p -> actions.onOpenMvPage(mv, p.cid, p.page) },
                // 退出播放页把看到哪儿交回视频流/历史，下次点它才有位置可接
                onProgress = { ms -> actions.onSaveVideoPos(mv.id, ms) },
                onNeedSocial = { actions.onNeedVideoSocial(mv) },
                    social = state.mvSocialUi(),
                    socialActions = mvSocialActions(actions, autoNext = { actions.onAutoNextMv(mv) }) { c ->
                        if (c.userSecUid.isNotBlank()) {
                            shell.overlays = shell.overlays + Overlay.AuthorSpace(0L, c.user, c.userSecUid)
                        } else if (c.userMid > 0L) {
                            shell.overlays = shell.overlays + Overlay.AuthorSpace(c.userMid, c.user)
                        }
                    },
            )
        }
    }

    // 「接着看？」：历史里点视频才弹，选哪个都明确写出来，避免又变成「一打开就跳 100 秒」
    shell.resumeCandidate?.let { (mv, ms) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { shell.resumeCandidate = null },
            title = { Text("接着上次看？") },
            text = {
                Text(
                    "《${mv.title}》上次看到 ${com.yanchi.music.ui.format.formatPlayTime(ms)}，继续还是从头？",
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        shell.resumeCandidate = null
                        com.yanchi.music.core.log.YLog.i("video", "历史续播：从 ${ms}ms 接着看 ${mv.id}")
                        actions.onOpenMvAt(mv, ms)
                    },
                ) { Text("从上次继续") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        shell.resumeCandidate = null
                        com.yanchi.music.core.log.YLog.i("video", "历史续播：从头看 ${mv.id}")
                        actions.onOpenMvAt(mv, 0L)
                    },
                ) { Text("从头播放") }
            },
        )
    }

    if (shell.queueOpen) {
        BackHandler { shell.queueOpen = false }
        OverlaySurface(zIndex = 3.5f) {
            QueueSheet(
                queue = state.queue,
                index = state.queueIndex,
                isPlaying = state.isPlaying,
                onPlayIndex = { i ->
                    shell.queueOpen = false
                    actions.onPlayInQueue(i)
                },
                onClose = { shell.queueOpen = false },
                dark = state.playerExpanded,
            )
        }
    }

    AnimatedVisibility(
        visible = state.playerExpanded && state.current != null,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        modifier = Modifier.fillMaxSize().zIndex(3f),
    ) {
        val song = state.current
        if (song != null) {
            BackHandler { actions.onCollapse() }
            PlayerScreen(
                song = song,
                index = state.queueIndex,
                total = state.queue.size,
                quality = state.currentQuality,
                selectedQuality = state.quality,
                isPlaying = state.isPlaying,
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                onToggle = actions.onToggle,
                onNext = actions.onNext,
                onPrev = actions.onPrev,
                onSeek = actions.onSeek,
                onCollapse = actions.onCollapse,
                lyrics = state.lyrics,
                lyricsLoading = state.lyricsLoading,
                isFavorite = (song.sourceId + "|" + song.id) in state.favorites,
                onToggleFavorite = { actions.onToggleFavorite(song) },
                onRotate = actions.onRotate,
                onOpenQueue = { shell.queueOpen = true },
                onSelectQuality = actions.onSelectQuality,
                repeatMode = state.repeatMode,
                onCycleRepeatMode = actions.onCycleRepeatMode,
                queueCover = state.queueCover,
                queueTitle = state.queueTitle,
                hint = state.notice?.text,
            )
        }
    }
}
