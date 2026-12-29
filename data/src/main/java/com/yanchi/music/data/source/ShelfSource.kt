package com.yanchi.music.data.source

import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Shelf

/**
 * 「发现页书架」这类**导航型能力**的接口：听书的分类书架、电台的地区架。
 *
 * 和 [MusicSource] 分开的理由：书架给的是「往哪儿翻」的入口，不是能搜/能播的源；
 * 一个站可以只有书架（蜻蜓的发现页分类就是它自家首页的骨架），
 * 也可以完全没有（B 站、抖音没有听书分类这回事）。
 *
 * **界面不许认具体实现**：`MusicViewModel` / `AppScaffold` / `PlaybackController`
 * 曾经直接写 `QingtingDiscover`、`SourceSlot.RADIO` 比 `"qingting"`、`sourceId = "qingting"`，
 * 等于把蜻蜓这个词焊死在 UI 里。现在界面只跟 `ShelfHub` 说话。
 *
 * 全部给默认实现，接一个新站只需实现给得出的那几个方法。
 */
interface ShelfSource {

    /** 源 id，和 `SourceRegistry` 里同名源保持一致（点卡片进详情时靠它选解析器） */
    val id: String

    /** 界面上怎么称呼这个站（「蜻蜓」），拼提示语和播放器署名用 */
    val shelfName: String

    /** 有听书分类书架（`bookCategories` + `bookShelf`） */
    val hasBooks: Boolean get() = false

    /** 有地区电台架（`radioRegions` + `radioShelf`） */
    val hasRadios: Boolean get() = false

    /**
     * 电台架里的条目是「直播频率」还是「节目专辑」。
     *
     * 蜻蜓的电台是频率：点进去没有节目单，`/ajax` 频道详情对 radioId 全 404，
     * 只能直接开播流。喜马拉雅那类是真专辑，点了要进详情页。
     */
    val radioIsLive: Boolean get() = false

    /** 听书子分类，**分类名 to 分类 id**（和界面 chip 的键值同向） */
    fun bookCategories(): List<Pair<String, String>> = emptyList()

    /**
     * 某个听书分类的书架。`catId` 由 [bookCategories] 给，特殊值 `"hot"` 表示热销榜。
     * 拉不到就给空表（不抛），和这几个接口原来的脾气一致 —— 界面自己判「空」要不要报原因。
     */
    suspend fun bookShelf(catId: String): List<Shelf> = emptyList()

    /** 电台地区/网络台，**地区名 to 地区 id** */
    suspend fun radioRegions(): List<Pair<String, String>> = emptyList()

    /** 某个地区的电台架；`regionId` 由 [radioRegions] 给，空串表示「还没选，拿你默认那个」 */
    suspend fun radioShelf(regionId: String): List<AlbumHit> = emptyList()
}
