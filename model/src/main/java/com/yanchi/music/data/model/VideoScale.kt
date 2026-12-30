package com.yanchi.music.data.model

/**
 * 视频视窗的填充方式：
 *  - [AUTO]    竖片子铺满、横片子适应
 *  - [FILL]    等比放大到铺满，超出裁掉（media3 ZOOM）
 *  - [FIT]     整幅画面都在，宁可留黑边
 *  - [STRETCH] 不保持比例硬拽到填满（media3 FILL）
 */
enum class VideoScale(val label: String) {
    AUTO("自动"),
    FILL("铺满"),
    FIT("适应"),
    STRETCH("拉伸");

    /** 点一下换下一档，AUTO → 铺满 → 适应 → 拉伸 → 回到自动 */
    fun next(): VideoScale = entries[(ordinal + 1) % entries.size]
}
