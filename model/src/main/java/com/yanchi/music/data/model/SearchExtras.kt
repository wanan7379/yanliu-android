package com.yanchi.music.data.model

/**
 * 综合搜索里的「歌手」「专辑」命中项：吃网易云 cloudsearch 的 type=100 / type=10，
 * 拿真艺人卡与专辑卡，而不是把歌曲结果按字段聚合。
 */
data class ArtistHit(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    /** 别名，例如周杰伦的 Jay Chou / 周董 */
    val alias: String = "",
    val songCount: Long = 0,
    val albumCount: Long = 0,
    /**
     * 这个歌手 id 属于哪个源。必须有：各站 id 都是裸数字，跨站会撞，
     * 少了它就不知道「点歌手卡」该找哪个源解析。
     */
    val sourceId: String = "",
)

data class AlbumHit(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val artist: String = "",
    /** 专辑内曲目数 */
    val size: Long = 0,
    /** 专辑属于哪个源：netease / ximalaya，点进专辑页时按它选解析器 */
    val sourceId: String = "netease",
    /** 网易云是「专辑」，喜马拉雅是「听书专辑」，界面上要区分 */
    val kind: String = "album",
    /** 源里标了整张要会员/付费（蜻蜓 free=false、懒人 payFree=1） */
    val paid: Boolean = false,
)
