package com.yanchi.music.data.source

import com.yanchi.music.data.source.MediaKind

/**
 * 一个源的全部元信息，只有这一份。
 *
 * 以前同一个源的名字/分组/是否需要登录/对照的 musicdl 类名散在 4 个地方
 * （`MusicViewModel` 的注册列表、`SourceCatalog.registryIdOf`、`SourcesScreen` 的分组、
 * `LoginSpecs` 的登录项），结果就是「加一个源要改五六处，漏一处就显示成未接入」。
 * 现在源自己声明 spec，别处一律从注册表读。
 */
data class SourceSpec(
    val id: String,
    val displayName: String,
    /** 能提供哪几类内容：音频 / 视频 / 有声书 / 电台 */
    val kinds: Set<MediaKind> = setOf(MediaKind.AUDIO),
    /** 设置页的「未接入清单」按这个分组：平台 / 聚合 / 其他 */
    val group: String = GROUP_AGGREGATE,
    /** 设置页副标题里的一句话：这个源怎么来的、有什么坑 */
    val note: String = "",
    /** 对照 musicdl 清单用的类名；null = 清单里没有这个东西 */
    val musicdlClient: String? = null,
    /** 域名级探测地址；null = 连域名都不敢确定，不做没根据的探测 */
    val probeUrl: String? = null,
    /** 这个站有登录项（见 `LoginSpecs`），设置页会画「去登录」 */
    val login: Boolean = false,
) {
    companion object {
        const val GROUP_PLATFORM = "平台"
        const val GROUP_AGGREGATE = "聚合"
        const val GROUP_OTHER = "其他"
    }
}
