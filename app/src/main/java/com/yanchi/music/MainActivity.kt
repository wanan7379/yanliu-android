package com.yanchi.music

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yanchi.music.ui.MusicViewModel
import com.yanchi.music.ui.screens.HomeScreen
import com.yanchi.music.ui.theme.YanTingTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            YanTingTheme {
                val vm: MusicViewModel = viewModel()
                val state by vm.state.collectAsStateWithLifecycle()
                HomeScreen(
                    state = state,
                    onQueryChange = vm::setQuery,
                    onSearch = vm::search,
                    onPlay = vm::play,
                    onToggle = vm::togglePlay,
                    onSeek = vm::seekTo,
                    onExpand = { vm.expandPlayer(true) },
                    onCollapse = { vm.expandPlayer(false) },
                    onNext = vm::next,
                    onPrev = vm::prev,
                )
            }
        }
    }
}
