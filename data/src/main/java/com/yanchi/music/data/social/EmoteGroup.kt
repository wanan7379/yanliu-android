package com.yanchi.music.data.social

/**
 * 一个表情包（面板里的一「页」）。
 *
 * 为什么要分组而不是一张大 map：B 站一个 business 下挂着好几套包（默认小黄脸、颜文字、各活动包），
 * 以前 `EmotePacks` 把它们拍平成 `code → url` —— 渲染够用，但**选表情时没法按包展示**，
 * 214 个码铺成一片谁也找不到。弹幕以后要复用同一块面板，更需要「一包一页」。
 *
 * [codes] 只存码本身（`[笑哭]`），图仍然走 `EmotePacks.merged()` / `DouyinEmotes.merged()`
 * 那张拍平表 —— 分开是为了「面板只认结构，渲染只认码」，两边不用互相同步。
 */
data class EmoteGroup(
    val id: String,
    val name: String,
    val codes: List<String>,
)
