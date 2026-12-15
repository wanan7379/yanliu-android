package com.yanchi.music.core.bus

/**
 * 总线 topic 的唯一来源。业务代码里**不许**裸写 topic 字符串。
 *
 * 命名规则：`域/事件`，小写、单层、无通配符。新增一个 topic 要能答出
 * 「谁发、谁收、为什么不能直传」，答不出就不该加（见清单第九节）。
 */
object Topic {
    /** 页面 → 播放中枢：播放、暂停、seek、倍速 */
    const val PLAYER_COMMAND = "player/command"

    /** 播放中枢 → 页面：位置/时长/状态/缓冲。不 retained，位置每 500ms 一条 */
    const val PLAYER_STATE = "player/state"

    /** 视频流分页到达 */
    const val VIDEO_FEED = "video/feed"

    /** 直链就绪 / 判死 / 切节点 */
    const val VIDEO_STREAM = "video/stream"

    /** 跨页面设置同步（清晰度偏好、弹幕开关这类配置） */
    const val UI_SETTING = "ui/setting"
}

/** 订阅只需要一个句柄来退订，别让调用方自己记 list。 */
fun interface BusSubscription {
    fun cancel()
}
