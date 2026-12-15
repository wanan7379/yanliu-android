package com.yanchi.music.core.quark

import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import java.io.IOException

/**
 * 夸克分享类站点的公共取流：各站自己负责「搜到条目 → 拿到一个 pan.quark.cn/s/xxx 分享链接」，
 * 剩下的转存、直链、播放头都统一走 [QuarkStaging]。
 *
 * kkws / 黑山 / 5song / 歌曲客 / 歌曲海 / 下个吧 都是这个形状，只有搜索与解密的页面结构不同。
 */
abstract class QuarkShareSource : MusicSource {

    /** 子类实现：把一条搜索结果解析成一个夸克分享链接；解析不出来返回 null */
    protected abstract suspend fun shareUrl(song: Song): String?

    override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? {
        if (QuarkClient.cookie().isNullOrBlank()) {
            throw IOException("need-login: 播放 ${displayName} 的曲目要先登录夸克网盘")
        }
        val share = shareUrl(song) ?: return null
        val staged = QuarkStaging.stage(share) ?: return null
        val ext = staged.fileName.substringAfterLast('.', "mp3").lowercase()
        return StreamInfo(
            url = staged.downloadUrl,
            quality = if (ext == "flac" || ext == "wav" || ext == "ape") Quality.LOSSLESS else Quality.HIGH,
            sizeBytes = 0L,
            format = ext,
            headers = QuarkStaging.playHeaders().orEmpty(),
        )
    }

    override suspend fun lyric(song: Song): String? = null
}
