package com.yanchi.music.data.model

/**
 * 发现页的一块书架：一行标题 + 一排卡片。
 * 具名类型代替 `Pair<String, List<AlbumHit>>`，界面与源都按名字说话，不认下标。
 */
data class Shelf(
    val title: String,
    val items: List<AlbumHit>,
)
