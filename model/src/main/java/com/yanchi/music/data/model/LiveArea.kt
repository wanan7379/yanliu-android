package com.yanchi.music.data.model

/**
 * 直播分区：一级分区下挂二级分区，界面顶部那排 chip 就是它。
 *
 * 单独一个模型而不塞进 [LiveRoom]：分区是筛选维度，不是房间属性（同一房间会换分区）。
 * 没有分区概念的源在 `LiveSource.areas` 上留空，界面不画那排 chip。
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
     * 跨源归并组：各家把「同一类内容」叫不同名字（B 站「网游」/ 虎牙「网游竞技」），
     * 界面第一排 chip 按这个字段归并。空 = 用 [name] 自己当组。
     * 由源自己声明，界面不维护映射表。
     */
    val group: String = "",
) {
    val isChild: Boolean get() = parentId.isNotBlank()

    /** 归并组名；没声明就用自己名字 */
    val groupKey: String get() = group.ifBlank { name }
}
