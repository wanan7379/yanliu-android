package com.yanchi.music.data.model

/** 音质档位，order 越大越好；解析时从高到低降级尝试 */
enum class Quality(val label: String, val rank: Int) {
    JYMASTER("臻音", 7),
    HIRES("Hi-Res", 6),
    LOSSLESS("无损", 5),
    DOLBY("杜比", 4),
    EXHIGH("极高", 3),
    HIGH("较高", 2),
    STANDARD("标准", 1);

    /** 网易云的 level 名 */
    fun neteaseLevel(): String = when (this) {
        JYMASTER -> "jymaster"
        HIRES -> "hires"
        LOSSLESS -> "lossless"
        DOLBY -> "dolby"
        EXHIGH -> "exhigh"
        HIGH -> "higher"
        STANDARD -> "standard"
    }

    companion object {
        /** 从高到低的降级顺序，排除 dolby（需要 mp4 容器，播放器另作处理） */
        val fallbackChain: List<Quality> = listOf(JYMASTER, HIRES, LOSSLESS, EXHIGH, HIGH, STANDARD)

        /** 网易云回包里的 `level` 名 → 档位；认不出返回 null（调用方再按容器/码率推） */
        fun fromNeteaseLevel(level: String): Quality? =
            entries.firstOrNull { it.neteaseLevel() == level.lowercase() }
    }
}

data class Song(
    val id: String,
    val sourceId: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String?,
    val durationMs: Long,
    /** 源内附加标识，例如咪咕的 copyrightId */
    val extra: String = "",
    /** 源里标了要会员/付费才能听：界面上打标签，别让人以为是取流失败 */
    val paid: Boolean = false,
) {
    val durationLabel: String
        get() {
            if (durationMs <= 0L) return "--:--"
            val totalSec = durationMs / 1000
            val m = totalSec / 60
            val s = totalSec % 60
            return "%d:%02d".format(m, s)
        }
}

/** 解析出来的可播放流 */
data class StreamInfo(
    val url: String,
    val quality: Quality,
    val sizeBytes: Long,
    val format: String,
    /** 播放时必须带的请求头（B 站 CDN 校验 UA/Referer，缺了直接 403） */
    val headers: Map<String, String> = emptyMap(),
)

sealed interface SourceError {
    data class Unavailable(val reason: String) : SourceError
    data class Network(val cause: Throwable) : SourceError
    data class Unknown(val cause: Throwable) : SourceError
}
