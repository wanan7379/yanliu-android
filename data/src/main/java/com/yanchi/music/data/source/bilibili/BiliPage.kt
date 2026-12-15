package com.yanchi.music.data.source.bilibili

/**
 * B 站一条稿件的「分 P」。
 *
 * 一个 bvid 底下可以有 p1、p2…… 多个片段，每段有自己的 cid，
 * playurl 只认 cid，所以换 P 必须重新取一次流，不能只换 bvid。
 */
data class BiliPage(
    /** 第几 P，从 1 开始，界面上就显示这个序号 */
    val page: Int,
    val cid: Long,
    /** 这一段自己的标题（就是播放页顶上要显示的那行） */
    val part: String,
    val durationMs: Long = 0L,
)
