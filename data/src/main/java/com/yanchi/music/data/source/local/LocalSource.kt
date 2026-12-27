package com.yanchi.music.data.source.local

import com.yanchi.music.data.source.HttpSource
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.local.LocalLibrary
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import java.io.File
import com.yanchi.music.data.source.SourceSpec

/**
 * 本地文件源：曲目来自 MediaStore，播放时直接把 content:// 交给播放器（ExoPlayer 原生支持）。
 * 不参与在线跨源兜底搜索，只用来解析本地曲目。
 */
class LocalSource : HttpSource() {
    override val id = LocalLibrary.ID
    override val displayName = "本地"

    override val spec = SourceSpec(
        id = LocalLibrary.ID,
        displayName = "本地",
        group = SourceSpec.GROUP_OTHER,
        note = "手机里的音频文件，不参与在线搜索",
        // 本地不是「在线取数的一类内容」，行尾拼「· 音乐」是噪声
        hideKindsLabel = true,
    )

    /** 本地文件没有登录态、也不取直链，一句话状态就这一种 */
    override fun statusLine(state: com.yanchi.music.core.auth.AuthProbe.State): String = "本地文件"

    /** 不联网、没有「试一下」；它就是手机里的文件 */
    override val canProbe: Boolean get() = false
    override val probeInBatch: Boolean get() = false
    override val localFile: Boolean get() = true

    override suspend fun search(keyword: String, page: Int, size: Int): List<Song> {
        val all = LocalLibrary.cached()
        if (keyword.isBlank()) return all.take(size)
        val k = keyword.trim()
        return all.filter { it.title.contains(k, true) || it.artist.contains(k, true) }.take(size)
    }

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? {
        // MediaStore 的 DATA 是裸路径，ExoPlayer 需要带 scheme 才认；
        // 统一转成 content://（分区存储下也读得到，且不需要存储权限携带）
        val url = "content://media/external/audio/media/${song.id}"
            .takeIf { song.id.isNotBlank() && song.id.all { ch -> ch.isDigit() } }
            ?: song.extra.takeIf { it.isNotBlank() }?.let { raw ->
                if (raw.startsWith("http") || raw.startsWith("content://") || raw.startsWith("file://")) raw
                else "file://" + raw
            } ?: return null
        return StreamInfo(
            url = url,
            quality = Quality.STANDARD,
            sizeBytes = 0L,
            format = "本地",
        )
    }

    /** 同目录同名 .lrc；读不到（受分区存储限制）就当没有，不编造 */
    override suspend fun lyric(song: Song): String? {
        val path = song.extra
        if (!path.startsWith("/")) return null
        return runCatching {
            val audio = File(path)
            val lrc = File(audio.parentFile, audio.nameWithoutExtension + ".lrc")
            if (lrc.exists() && lrc.canRead()) {
                YLog.i("local", "读到本地歌词 ${lrc.name}")
                lrc.readText()
            } else null
        }.getOrNull()
    }

    override fun supportedQualities(): List<Quality> = listOf(Quality.STANDARD)
}
