package com.yanchi.music.data.model

/**
 * 音乐人页的数据。来源是网易云 `api/v1/artist/{id}`（带登录 Cookie 才可用；
 * 未登录同域接口会回 -462 风控），热门歌曲在同一个响应里，专辑另起一个
 * `api/artist/albums/{id}?limit=12`。
 * 实测 2026-12-09：薛之谦 id=5781 返回 name/briefDesc/picUrl + hotSongs 50 首 + 12 张专辑。
 */
data class ArtistDetail(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val alias: String = "",
    val brief: String = "",
    val songCount: Long = 0,
    val albumCount: Long = 0,
    val songs: List<Song> = emptyList(),
    val albums: List<AlbumHit> = emptyList(),
)
