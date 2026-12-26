package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.ArtistDetail
import kotlinx.serialization.json.JsonElement

/**
 * 音乐人页（`artist` 段）的执行器。
 *
 * 三件事，各自还是「取一页 → 切行 → 按字段规则取值」，和搜索/专辑共用 [DeclText]：
 *  1) 主体：`info` 一次请求，取名字/简介/计数（不产 Song，所以按标量取）
 *  2) 热门歌曲：`songs` 一次请求，走 [DeclText.mapSong] —— 出来的 `Song` 直接能进队列播放
 *  3) 专辑墙：`albums` 一次请求（可选），按 `AlbumHit` 取
 *
 * 拆出来而不是塞进 [DeclAlbum]：那一层的前提是「按内容类别分组」，音乐人页没有类别；
 * 塞进去会逼着配置写一个假的 `kind`。
 */
internal class DeclArtist(
    private val cfg: SourceConfig,
    private val id: String,
    private val vars: DeclVars,
    private val net: DeclNet,
) {
    private val log = "decl"

    suspend fun artistDetail(artistId: String): ArtistDetail? {
        val spec = cfg.artist ?: return null
        // `id` 是这个源自己的形态（酷狗是纯数字、QQ 是十六进制串），配置按 `${id}` 引用
        val ctx = vars.ctxFor("", 0, 0) + mapOf("id" to artistId, "artistId" to artistId)

        val infoRow = runCatching {
            val body = net.fetchWithRetry(spec.info, ctx)
            val root = AppJson.parseToJsonElement(body)
            val node: JsonElement = spec.infoPath?.let { JsonPath.pick(root, it) } ?: root
            frow(node)
        }.getOrElse {
            YLog.w(log, "$id 音乐人 $artistId 主体取不到：${it.message}")
            return null
        }

        fun info(key: String): String? = DeclText.fieldOf(infoRow, spec.info, key, id)
        val name = info("name")?.takeIf { it.isNotBlank() } ?: run {
            // 主体没名字，多半是 id 用错了（或这个源把 id 藏在别的参数里）。说清楚，别给个空壳页
            YLog.w(log, "$id 音乐人 $artistId 主体里没有名字，字段规则可能对不上响应结构")
            return null
        }

        val songs = runCatching {
            val body = net.fetchWithRetry(spec.songs, ctx)
            DeclText.filterRows(DeclText.rowsIn(body, spec.songs, id), spec.songs, id)
                .mapNotNull { DeclText.mapSong(it, spec.songs, id, ctx) }
                .distinctBy { it.id }
        }.getOrElse {
            YLog.w(log, "$id 音乐人 $name 热门歌曲取不到：${it.message}")
            emptyList()
        }

        val albums = spec.albums?.let { a ->
            runCatching {
                val body = net.fetchWithRetry(a, ctx)
                DeclText.rowsIn(body, a, id).mapNotNull { row ->
                    val aid = DeclText.fieldOf(row, a, "id", id) ?: return@mapNotNull null
                    AlbumHit(
                        id = aid,
                        name = DeclText.fieldOf(row, a, "name", id)
                            ?: DeclText.fieldOf(row, a, "title", id)
                            ?: return@mapNotNull null,
                        coverUrl = DeclText.fieldOf(row, a, "cover", id),
                        artist = DeclText.fieldOf(row, a, "artist", id) ?: name,
                        size = DeclText.fieldOf(row, a, "size", id)?.toLongOrNull() ?: 0L,
                        sourceId = id,
                    )
                }.distinctBy { it.id }
            }.getOrElse {
                YLog.w(log, "$id 音乐人 $name 专辑取不到：${it.message}")
                emptyList()
            }
        }.orEmpty()

        YLog.i(log, "$id 音乐人 $name($artistId)：${songs.size} 首 / ${albums.size} 张专辑")
        return ArtistDetail(
            id = artistId,
            name = name,
            coverUrl = info("cover"),
            alias = info("alias").orEmpty(),
            brief = info("brief").orEmpty(),
            songCount = info("songCount")?.toLongOrNull() ?: songs.size.toLong(),
            albumCount = info("albumCount")?.toLongOrNull() ?: albums.size.toLong(),
            songs = songs,
            albums = albums,
        )
    }

    private fun frow(el: JsonElement) = DeclText.Row.Json(el)
}
