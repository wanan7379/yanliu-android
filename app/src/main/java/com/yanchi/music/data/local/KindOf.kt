package com.yanchi.music.data.local

import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.SourceRegistry

/**
 * 历史 / 队列里那条记录属于哪一栏。
 *
 * 以前这里按源 id 写死（"lizhi" -> radio、"ximalaya" -> audiobook…），
 * 新增一个电台站就得回来补一行，还容易漏。现在统一问源自己声明的 [MediaKind]。
 */
object KindOf {

    /** 界面上用的分类名：song / audiobook / radio / video */
    fun source(sourceId: String): String {
        val kinds = SourceRegistry.byId(sourceId)?.kinds ?: return "song"
        return when {
            // 同时属于两类的（蜻蜓）按历史口径优先算有声书，跟老数据保持一致
            MediaKind.AUDIOBOOK in kinds -> "audiobook"
            MediaKind.RADIO in kinds -> "radio"
            MediaKind.VIDEO in kinds -> "video"
            else -> "song"
        }
    }
}
