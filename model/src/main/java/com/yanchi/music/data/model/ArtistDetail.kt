package com.yanchi.music.data.model

/**
 * 音乐人页的数据。来源是网易云 `api/v1/artist/{id}`（未登录同域接口会回 -462 风控），
 * 热门歌曲在同一个响应里，专辑另起 `api/artist/albums/{id}?limit=12`。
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
