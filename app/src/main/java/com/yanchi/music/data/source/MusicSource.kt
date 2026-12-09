package com.yanchi.music.data.source

import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo

/**
 * 一个音乐源的契约。新增平台只要实现它，UI 和播放器不用改。
 */
interface MusicSource {
    val id: String
    val displayName: String

    suspend fun search(keyword: String, page: Int = 0, size: Int = 20): List<Song>

    /**
     * 取可播放直链。直链带时效签名，所以每次播放前都要现解析，不能缓存 URL。
     * @return null 表示该曲目在当前条件下不可用（版权/VIP/接口失效）
     */
    suspend fun resolveStream(song: Song, preferred: Quality = Quality.EXHIGH): StreamInfo?

    suspend fun lyric(song: Song): String?

    /**
     * 列表里没带封面的源（音乐库这类要按 pic_id 现问的），播放前来补一张。
     * 默认 null，表示该源自己也不提供封面。
     */
    suspend fun cover(song: Song): String? = null

    /** 搜索结果缺时长时补一次（咪咕列表不带时长，得单独查详情）。不支持就返回 null */
    suspend fun enrichDuration(song: Song): Long? = null

    /** 可尝试的音质档位，用于 UI 展示「能拿到什么」 */
    fun supportedQualities(): List<Quality>
}

object SourceRegistry {
    private val sources = linkedMapOf<String, MusicSource>()

    fun register(source: MusicSource) {
        sources[source.id] = source
    }

    fun all(): List<MusicSource> = sources.values.toList()

    /** 在线音源，不含本地文件源（本地不参与「几个源一起搜」的统计） */
    fun online(): List<MusicSource> = sources.values.filter { it.id != "local" }

    fun byId(id: String): MusicSource? = sources[id]

    fun default(): MusicSource = sources.values.first()
}
