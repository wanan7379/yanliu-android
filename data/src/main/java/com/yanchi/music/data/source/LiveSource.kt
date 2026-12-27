package com.yanchi.music.data.source

import com.yanchi.music.data.model.LiveArea
import com.yanchi.music.data.model.LiveRoom

/**
 * 直播能力的契约。**和 [MusicSource] / [VideoSource] 平行**，但故意不继承任何一个：
 * 直播源不是音乐源（不能往热歌池交歌、不该出现在「音乐主力源」候选里），
 * 也不是视频源（没有分P/弹幕/取流这套东西）。
 *
 * 为什么单开一个接口（念澄 2026-12-27：以后还要接别的直播源）：
 * - 直播页只问 [LiveSource] 要「推荐流一页」「搜一页」，不问注册表里那个具体的类；
 *   以后接虎牙/斗鱼，只是 `SourceRegistry.registerLive(...)` 多一行，界面一行不动。
 * - 每个方法默认空实现：源没有这个能力就是没有，拿空继续走，不按 id 硬分派。
 */
interface LiveSource {

    /** 源 id。和它的音乐/视频源同 id 时**共用同一个开关**（B 站关了就都不出） */
    val id: String

    /** 界面上显示的名字（「这是哪个站的直播间」用） */
    val liveName: String

    /**
     * 推荐流一页。`page` 从 0 起。
     * 换一批式的源（没有真页码）在第 0 页之后返回空即可，中间层会把它当「到底」。
     */
    suspend fun recommend(page: Int = 0, size: Int = 30): List<LiveRoom> = emptyList()

    /**
     * 按关键词搜直播间。`page` 从 0 起。
     * 搜不到就空列表，不抛；没法搜的源（接口要登录/要签名）直接留默认空。
     */
    suspend fun search(keyword: String, page: Int = 0, size: Int = 30): List<LiveRoom> = emptyList()

    /**
     * 分区树（一级 + 它下面的二级，摊平成一个列表也行、按 [LiveArea.parentId] 认父子）。
     * 没有分区概念的源留空：界面不会画那排 chip，只走推荐 + 搜索。
     */
    suspend fun areas(): List<LiveArea> = emptyList()

    /**
     * 按分区要直播间一页。`parentId` 一级分区，`areaId` 二级分区（空 = 这个一级下的全部）。
     * 默认空 = 这个源不支持分区筛选，中间层会把它跳过。
     */
    suspend fun areaRooms(parentId: String, areaId: String = "", page: Int = 0, size: Int = 30): List<LiveRoom> = emptyList()
}
