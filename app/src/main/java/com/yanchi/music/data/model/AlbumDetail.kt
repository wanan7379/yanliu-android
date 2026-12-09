package com.yanchi.music.data.model

/**
 * 专辑详情页的数据。歌曲列表就是这张专辑的全部（或可拿到的）曲目，
 * 点一首直接按 sourceId 走原有取流链路，不经过搜索页。
 */
data class AlbumDetail(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val artist: String = "",
    val sourceId: String = "netease",
    val kind: String = "album",
    val description: String = "",
    /** 来源站点报的曲目总数 */
    val totalCount: Long = 0,
    val songs: List<Song> = emptyList(),
    /** 拿不全时给用户看的实话，例如「免登录只放开前 30 集」 */
    val note: String = "",
)
