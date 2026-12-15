package com.yanchi.music.data.model

/**
 * 视频视窗的填充方式。一屏之内怎么摆一张片：
 *  - [AUTO]    不改用户预期：竖片子铺满、横片子适应（这是以前写死在 update 里的规则）
 *  - [FILL]    铺满：等比放大到铺满屏幕，超出部分裁掉（media3 的 ZOOM）
 *  - [FIT]     适应：整幅画面都在，宁可留黑边
 *  - [STRETCH] 拉伸：不保持比例，硬拽到填满（media3 的 FILL）
 */
enum class VideoScale(val label: String) {
    AUTO("自动"),
    FILL("铺满"),
    FIT("适应"),
    STRETCH("拉伸");

    /** 点一下换下一档，AUTO → 铺满 → 适应 → 拉伸 → 回到自动 */
    fun next(): VideoScale = entries[(ordinal + 1) % entries.size]
}
