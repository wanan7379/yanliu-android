package com.yanchi.music.data.model

/**
 * UP 主账号信息（B 站 `x/space/wbi/acc/info`）。
 *
 * 只放界面上真的会显示的四五样，粉丝数这类统计缺失记 0，界面上就少显示一行，不编数字。
 */
data class SpaceUser(
    val mid: Long,
    val name: String,
    val face: String? = null,
    val sign: String = "",
    val follower: Long = 0L,
    val following: Long = 0L,
)
