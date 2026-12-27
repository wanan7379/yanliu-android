package com.yanchi.music.data.model

/**
 * 直播分区。一级分区（娱乐 / 网游 / 手游 / 单机 / 电台 / 虚拟主播 / 聊天室…）下面挂二级分区，
 * 界面顶部那排 chip 就是它：一级一排、点开一级再出一排二级。
 *
 * 为什么单独一个模型而不是给 [LiveRoom] 加字段：分区是**筛选维度**，不是房间属性。
 * 同一个房间今天在「无畏契约」明天可能在「英雄联盟」，而筛选树本身长得像一棵树。
 *
 * 各站都摊成这个形状：B 站 `room/v1/Area/getList` 直接给树，虎牙/斗鱼的分类表也这么套。
 * 没有分区概念的源（比如只给推荐流的）在 [LiveSource.areas] 上留空即可，界面不会画那排 chip。
 */
data class LiveArea(
    /** 站内分区 id。B 站一级 id 很小（1/2/3/6/9/14），二级是几百 */
    val id: String,
    val name: String,
    /** 挂在哪个一级分区下。一级分区自己这里为空 */
    val parentId: String = "",
    val parentName: String = "",
    /** 这条来自哪个源：分区 id 各站会撞 */
    val sourceId: String = "bilibili",
    /**
     * **跨源归并组**。各家把「同一类内容」叫不同名字（B 站「网游」/ 虎牙「网游竞技」），
     * 界面第一排 chip 按这个字段归并，点一次就能拿到多个源的内容。
     *
     * 空 = 用 [name] 自己当组（这个分区只有一家有，不需要和别人并）。
     * 这个字段由**源自己**声明（它最清楚自己的分类对应哪一类），界面不维护映射表。
     */
    val group: String = "",
) {
    val isChild: Boolean get() = parentId.isNotBlank()

    /** 归并组名；没声明就用自己名字 */
    val groupKey: String get() = group.ifBlank { name }
}
