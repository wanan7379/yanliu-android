package com.yanchi.music.data.model

/**
 * 一条直播弹幕。**只留界面画得出来的东西**，不搬站点的原始字段。
 *
 * 直播间弹幕和点播弹幕（B 站视频的 `danmaku`）是两套东西：
 * 点播那条有时间轴位置、要跟着画面走；直播这条只有「谁、说了什么、什么时候」，
 * 到界面就是从下往上滚。别把两者合成一个模型 —— 合成之后每个字段都得写「这个只有点播有」。
 *
 * @property at 毫秒时间戳，来自站点的原始 `timeline` / `info[0][4]`。
 *   同一批（进房首屏）用它对时间；实时来的直接按到达顺序。0 = 站点没给。
 */
data class LiveDanmaku(
    val text: String,
    val user: String = "",
    val at: Long = 0L,
)
