package com.yanchi.music.data.model

/**
 * MV / 视频条目。
 *
 * 音乐源里只有 B 站能免登录拿到「完整带画面的视频流」，所以 MV 只走 B 站一条线：
 * 搜索用 search/type?search_type=video，播放用 player/playurl&fnval=1（返回音视频合一的 mp4 durl），
 * 而不是 fnval=16 的 dash（那是音、视频分离，得在播放器里合流）。
 */
data class MvItem(
    val id: String,
    /** B 站 aid：读评论要用（`x/v2/reply?oid=<aid>`）；非 B 站来源是 0 */
    val aid: Long = 0L,
    /** B 站 cid：读弹幕要用（`x/v1/dm/list.so?oid=<cid>`）。热门/推荐流里本来就带，省一次 pagelist */
    val cid: Long = 0L,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val durationMs: Long,
    /** 播放量，界面上按 万/亿 显示 */
    val playCount: Long = 0L,
    /**
     * 点赞量（B 站 `stat.like` / 抖音 `statistics.digg_count`）。
     *
     * 为什么必须单列一个字段：抖音 web feed 的 `statistics.play_count` **恒为 0**（2026-12-28
     * 真机日志：字段在、值是 0，`video.play_count` 直接没有），所以抖音那条永远画不出播放量。
     * 卡片不能因此一片空白 —— 播放量拿不到就画点赞，两个都拿到就都画。
     * 不许拿点赞冒充播放（那是编数字），只允许「这个位置改显示点赞」。
     */
    val likeCount: Long = 0L,
    /** 来源站，目前恒为 bilibili */
    val sourceId: String = "bilibili",
    /** 付费/会员内容（B 站充电专属、抖音付费短剧等） */
    val paid: Boolean = false,
    /** UP 主头像（B 站 `owner.face` / 搜索结果 `upic`）。视频流左上角那个圆头像用它 */
    val authorFace: String? = null,
    /** UP 主 mid：点头像进主页要用（space.bilibili.com/{mid}）；拿不到就是 0，头像是死的 */
    val authorMid: Long = 0L,
    /** 抖音作者 sec_uid：点头像进抖音主页要用（`douyin.com/user/{sec_uid}`）；其他源为空 */
    val authorSecUid: String = "",
    /** 抖音作者头像（`author.avatar_thumb`），没填就用 `authorFace` */
    val authorAvatar: String? = null,
    /** 已经现签好的可播直链（抖音主页投稿列表自带 `play_addr`，不必再开页面取一次） */
    val directUrl: String? = null,
)
