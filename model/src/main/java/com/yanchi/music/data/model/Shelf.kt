package com.yanchi.music.data.model

/**
 * 发现页的一块书架：一行标题 + 一排卡片。
 *
 * 蜻蜓听书分类的响应本身就是这个形状（`今日必听` / `更多小说` / `猜你喜欢`…），
 * 以前在 ViewModel 里用 `Pair<String, List<AlbumHit>>` 传，界面只认下标，
 * 换源以后谁是谁都看不出来。收成具名类型，界面和源都按名字说话。
 */
data class Shelf(
    val title: String,
    val items: List<AlbumHit>,
)
