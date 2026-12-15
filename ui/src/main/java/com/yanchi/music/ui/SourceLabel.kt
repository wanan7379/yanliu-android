package com.yanchi.music.ui

import com.yanchi.music.data.source.SourceRegistry

/**
 * 界面上显示的来源短名。
 * 抖音只走视频流、没注册成音频源，所以这里单独兜一下；其余从源注册表取。
 */
fun sourceLabel(id: String): String = when (id) {
    "douyin" -> "抖音"
    "bilibili" -> "B站"
    "local" -> "本地"
    else -> SourceRegistry.byId(id)?.displayName ?: id.ifBlank { "未知" }
}
