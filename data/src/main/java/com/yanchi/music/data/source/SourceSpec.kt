package com.yanchi.music.data.source

import com.yanchi.music.data.source.MediaKind

/**
 * 一个源的全部元信息，只有这一份。
 *
 * 以前同一个源的名字/分组/是否需要登录/对照的 musicdl 类名散在 4 个地方
 * （`MusicViewModel` 的注册列表、`SourcesScreen` 的分组、`LoginSpecs` 的登录项），结果就是「加一个源要改五六处，漏一处就显示成未接入」。
 * 现在源自己声明 spec，别处一律从注册表读。
 */
data class SourceSpec(
    val id: String,
    val displayName: String,
    /** 能提供哪几类内容：音频 / 视频 / 有声书 / 电台 */
    val kinds: Set<MediaKind> = setOf(MediaKind.AUDIO),
    /** 设置页按这个分组：平台 / 聚合 / 其他 */
    val group: String = GROUP_AGGREGATE,
    /** 设置页副标题里的一句话：这个源怎么来的、有什么坑 */
    val note: String = "",
    /** 这个站有登录项（见 `LoginSpecs`），设置页会画「去登录」 */
    val login: Boolean = false,
    /**
     * 内容源页「测一下」用哪个词试。空 = 按类别给默认（音源给歌名、听书站给书名）。
     *
     * 以前这是界面里一个 `when (id)`：`"lrts","ximalaya","qingting","lizhi" -> "鬼吹灯"`。
     * 加一个听书站就得回界面添一行，界面也就此知道了一串源 id。
     */
    val probeKeyword: String = "",
    /**
     * 「测一下」单个源的超时预算（毫秒），0 = 用默认 9 秒。
     *
     * 以前也是界面上的 `when (id)`：要现签/要探多节点的源（咪咕、酷狗、网易云…）给 18 秒，
     * 其余 9 秒。实测咪咕第一遍会超时、第二遍才 6.4 秒回来——9 秒对这类源确实不够，
     * 但「哪些源慢」是站点知识，该由源自己说。
     */
    val probeBudgetMs: Long = 0L,
    /**
     * 内容源列表那行末尾要不要拼「· 音乐·视频」这类类别标签。默认要。
     *
     * 本地文件不是「提供某一类内容」的在线源，拼个「音乐」上去纯属噪声；
     * 以前界面里为此写了 `if (src.id != "local")`。
     */
    val hideKindsLabel: Boolean = false,
) {
    companion object {
        const val GROUP_PLATFORM = "平台"
        const val GROUP_AGGREGATE = "聚合"
        const val GROUP_OTHER = "其他"
    }
}
