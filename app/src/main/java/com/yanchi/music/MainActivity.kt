package com.yanchi.music

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yanchi.music.ui.AppScaffold
import com.yanchi.music.ui.MusicViewModel
import com.yanchi.music.ui.theme.YanTingTheme

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 拒绝也不影响播放，仅没有通知卡片 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Android 13+ 通知需要运行时授权，否则系统播放卡片不显示
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            YanTingTheme {
                val vm: MusicViewModel = viewModel()
                val state by vm.state.collectAsStateWithLifecycle()
                AppScaffold(
                    state = state,
                    onQueryChange = vm::setQuery,
                    onSearch = vm::search,
                    onPlay = vm::play,
                    onPlayInQueue = vm::playInQueue,
                    onToggle = vm::togglePlay,
                    onSeek = vm::seekTo,
                    onExpand = { vm.expandPlayer(true) },
                    onCollapse = { vm.expandPlayer(false) },
                    onNext = vm::next,
                    onPrev = vm::prev,
                    onPlayNext = vm::enqueueNext,
                    onToggleFavorite = vm::toggleFavorite,
                )
            }
        }
    }
}
