package com.yanchi.music.data.source

/**
 * 内容源的分类。一个源可以同时属于多类：
 * 蜻蜓既给有声书频道，也给电台频道；B 站只出视频；喜马拉雅只出有声书。
 *
 * 以前这些判断散在 ViewModel 里，写成 `id == "ximalaya"` / `id == "lizhi"` 这种硬编码，
 * 结果「听书」只认喜马拉雅一个源、「电台」只认荔枝一个源，开关也只对歌起作用。
 * 现在统一走这里：谁属于哪一类由源自己声明，调用方只按类取源并照 [SourceRegistry.enabled] 过滤开关。
 */
enum class MediaKind(val label: String) {
    /** 普通歌曲：网易云、酷我、咪咕这些 */
    AUDIO("音频"),

    /** 视频：B 站、抖音 */
    VIDEO("视频"),

    /** 有声书：喜马拉雅、懒人听书，蜻蜓的书频道也算 */
    AUDIOBOOK("有声书"),

    /** 电台 / 播客：荔枝、蜻蜓 */
    RADIO("电台"),
}

/** 落盘/播放历史用的一级分类名，和 PlayHistory 里已有的字符串（song/video/audiobook/radio）保持一致 */
fun MediaKind.historyName(): String = when (this) {
    MediaKind.AUDIO -> "song"
    MediaKind.VIDEO -> "video"
    MediaKind.AUDIOBOOK -> "audiobook"
    MediaKind.RADIO -> "radio"
}

/** 界面传上来的类别串（"album" / "audiobook" / "radio" / "video"）→ 枚举；认不出就当歌曲 */
fun mediaKindOf(kind: String?): MediaKind = when (kind?.trim()?.lowercase()) {
    "audiobook", "book" -> MediaKind.AUDIOBOOK
    "radio", "live", "host" -> MediaKind.RADIO
    "video", "mv" -> MediaKind.VIDEO
    else -> MediaKind.AUDIO
}
