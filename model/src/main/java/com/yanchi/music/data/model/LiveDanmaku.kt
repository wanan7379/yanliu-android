package com.yanchi.music.data.model

/**
 * 一条直播弹幕，只留界面画得出来的东西。
 *
 * 与点播弹幕分成两个模型：点播那条要跟画面时间轴走，直播这条只有「谁、说了什么、何时」。
 * 合成之后每个字段都得写「这个只有点播有」。
 *
 * @property at 毫秒时间戳，来自站点的 `timeline` / `info[0][4]`。0 = 站点没给。
 */
data class LiveDanmaku(
    val text: String,
    val user: String = "",
    val at: Long = 0L,
)
