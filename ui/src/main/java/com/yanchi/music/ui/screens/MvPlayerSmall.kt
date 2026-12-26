package com.yanchi.music.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.ui.theme.Palette

/**
 * MV 播放页的两块小浮层：播不动的提示、沉浸态的提示。
 *
 * 原来都埋在 `MvPlayerScreen` 的 Box 里，各自十来行，放在中间最挡读代码的连贯性。
 * 这两个都只是「给个说法」，没有自己的状态，所以纯参数进、纯画法出。
 */

/** 这条播不动：写清原因 + 一个重试。错误原文照抄，不美化 */
@Composable
internal fun MvErrorOverlay(
    error: String,
    onRetry: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "这条播不动（$error）",
            fontSize = 13.sp,
            color = Color.White.copy(alpha = 0.8f),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "重试",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Palette.Amber)
                .clickable(onClick = onRetry)
                .padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}

/** 沉浸态里控件全收，给一句提示，免得人以为卡住。`BoxScope` 是因为它要叠在画面正中 */
@Composable
internal fun BoxScope.MvImmersiveHint(visible: Boolean) {
    if (!visible) return
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Text(
            text = "轻点屏幕退出沉浸",
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.6f),
            modifier = Modifier
                .align(Alignment.Center)
                .clip(RoundedCornerShape(50))
                .background(Color(0x66000000))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}
