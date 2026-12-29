package com.yanchi.music.ui

/**
 * 一条给用户看的话，带「为什么」和「接下来能做什么」。
 * 以前全 App 只有一个 `message: String?`（15 处赋值、5 处硬编码文案），
 * 失败了不能分级、不能带动作、关掉就再也找不回来。
 */
enum class NoticeKind { Info, Login, Network, Paid, Schema, SourceOff }

/** 给用户看的分类名：视频页把失败原因带上，才知道该换节点还是该登录 */
fun NoticeKind.label(): String = when (this) {
    NoticeKind.Info -> "提示"
    NoticeKind.Login -> "需登录"
    NoticeKind.Network -> "网络/风控"
    NoticeKind.Paid -> "需会员"
    NoticeKind.Schema -> "接口没给"
    NoticeKind.SourceOff -> "源被关"
}

/**
 * 提示可以带的页面跳转目标。界面层（`AppScaffold`）负责把它翻成真正的导航动作，
 * 所以提示的构造方（[PlaybackController]、各个 Controller）不用拿到导航能力。
 */
sealed interface NoticeRoute {
    /** 展开全屏播放页（「已切到 X 播放」这类提示最常去的下一页） */
    data object Player : NoticeRoute

    /** 切到底部某一栏（发现 / 音乐 / 视频 / 直播 / 我的） */
    data class Tab(val tab: com.yanchi.music.ui.components.AppTab) : NoticeRoute

    /** 压一个覆盖层页面（设置 / 内容源 / 缓存 / 歌单 / 作者主页 …） */
    data class Page(val overlay: Overlay) : NoticeRoute
}

/**
 * @param actionLabel 非空时右侧出一个可点按钮，例如「去登录」「重试」
 * @param onAction 点按钮执行；由 ViewModel 侧构造，所以通常是一次重新解析/重新拉取
 * @param route 非空时提示右侧出「查看」入口，点它跳到对应页面（弱提示也能顺着走）
 * @param routeLabel 「查看」按钮上的字，按目标页面改（去播放页 / 看直播 / 开设置）
 */
class Notice(
    val kind: NoticeKind,
    val text: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    val route: NoticeRoute? = null,
    val routeLabel: String = "查看",
) {
    /** 同 kind 同文案算同一条，Compose 里换进来新实例也不会每次重组都当新状态 */
    override fun equals(other: Any?): Boolean =
        other is Notice && other.kind == kind && other.text == text &&
            other.actionLabel == actionLabel && other.route == route

    override fun hashCode(): Int =
        ((kind.hashCode() * 31 + text.hashCode()) * 31 + (actionLabel?.hashCode() ?: 0)) * 31 +
            (route?.hashCode() ?: 0)
}
