package com.yanchi.music.data.live

/**
 * 「这个直播间到底是不是只有声音」的判定。
 *
 * 为什么要有这个：B 站「聊天室」区（父分区 14，含「点唱」「交友」）有一类**语音直播**——
 * 主播不开摄像头，站方仍然给一条完整的 HLS，里面是 **AAC 48k 立体声 + 一段 100×178 的
 * h264 占位画面**（2026-12-28 拉流 ffprobe 实测：`live_yx7wqvphh8-…ts` → `aac,48000,2` 与
 * `h264,100,178`）。把这块 100 宽的画面铺满屏，只会得到一张糊掉的色块；
 * 而它真正的价值在音频。
 *
 * 同区还有一个反例：`27632810`「全麦颜值歌手」是 **540×960** 的真竖屏画面，主播确实在出镜。
 * 所以「聊天室区 = 语音房」「`is_portrait` = 语音房」这两种按分区/字段的推断**都不成立**
 * （实测 `is_portrait` 两个房间都是 true，列表接口 `getRoomList` 里甚至没有这个字段）。
 * 唯一可靠的信号是**解码出来的画面尺寸**，所以判定放在播放器就绪之后，不认具体站。
 *
 * 阈值 240：实测语音占位 100、真竖屏 540，中间隔着 5 倍，取 240 不会误伤。
 */
object LiveModes {

    /** 画面宽度不超过这个值，就认为它只是站方的占位画面（不是真画面） */
    const val VOICE_MAX_WIDTH = 240

    /**
     * 只有声音？
     *
     * - `hasVideoTrack = false`：整条流没有视频轨（虎牙/斗鱼的部分语音房就是这样），只能是声音。
     * - 有视频轨但宽度在 `1..240`：B 站语音房的占位画面。
     * - 有视频轨、宽度未知（0）：**不判**。fmp4 的首帧比 `STATE_READY` 晚到，
     *   这时 width 还是 0，把它当语音房会让真视频房闪一下封面再切回来。等 `onVideoSizeChanged` 再定。
     */
    fun voiceOnly(hasVideoTrack: Boolean, videoWidth: Int): Boolean {
        if (!hasVideoTrack) return true
        return videoWidth in 1..VOICE_MAX_WIDTH
    }
}
