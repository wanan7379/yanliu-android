package com.yanchi.music.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.ui.components.AppTab

/**
 * 覆盖层页面。页面之间的关系只有一条：越靠后进入的越在上面。
 * 以前这里是六个互不相干的布尔值（sourcesOpen / logsOpen / cacheOpen / localOpen ...），
 * 谁压谁全靠 if 先后顺序，登录页套在音源页上还要写 `sourcesOpen && loginSpec == null` 这种补丁。
 * 收成一个栈之后，叠层顺序、返回键该退哪一层，都只由栈决定。
 */
sealed interface Overlay {
    data object Settings : Overlay
    data object Sources : Overlay
    data object Logs : Overlay
    data object Cache : Overlay
    data object Local : Overlay
    data class Playlist(val kind: String) : Overlay
    data class Login(val spec: LoginSpec) : Overlay
    data object DouyinVerify : Overlay
    /** 作者主页：B 站给 mid，抖音给 sec_uid（`douyin.com/user/{sec_uid}`） */
    data class AuthorSpace(val mid: Long, val name: String, val secUid: String = "") : Overlay
    /** 直播间（全屏，走在覆盖层栈里，返回就是退出） */
    data class LiveRoom(val room: com.yanchi.music.data.model.LiveRoom) : Overlay
}

/**
 * 页面骨架自己的状态：现在在哪一栏、搜索页开没开、覆盖层栈顶是谁、几个需要跨页面共享的计数。
 *
 * 以前这些是 AppScaffold 里的一堆局部 `var ... by remember`，页面一拆文件就传不动了；
 * 收成一个对象之后，路由（[AppContent]）、覆盖层（[AppOverlayStack]）、播放层（[AppPlayerLayers]）
 * 读写的都是同一份，返回值与叠层顺序的口径也只有这里一处。
 *
 * 只有 [tab] 与 [searchOpen] 进 [Saver]：它们跨进程重建要复原（旋转屏幕不能跳回音乐页），
 * 其余（覆盖层栈、队列弹层、「接着看」询问）和原来一样，重建即清空。
 */
@Stable
class AppShell(
    tab: AppTab,
    searchOpen: Boolean,
) {
    var tab by mutableStateOf(tab)
    var searchOpen by mutableStateOf(searchOpen)
    var overlays by mutableStateOf<List<Overlay>>(emptyList())

    /** 音源页的「重读版本」：从登录页退出来要让它重读 cookie/开关状态 */
    var sourcesVersion by mutableIntStateOf(0)

    /** 歌单页的「重读版本」：喜欢/取消喜欢之后要让它重算一次列表 */
    var playlistVersion by mutableIntStateOf(0)

    /** 播放队列弹层（播放页右上角进） */
    var queueOpen by mutableStateOf(false)

    /** 点历史里的视频、而且有进度时先问一句：从上次接着看还是从头 */
    var resumeCandidate by mutableStateOf<Pair<com.yanchi.music.data.model.MvItem, Long>?>(null)

    fun push(overlay: Overlay) {
        overlays = overlays + overlay
    }

    fun pop() {
        val top = overlays.lastOrNull() ?: return
        overlays = overlays.dropLast(1)
        // 从登录页退出来，音源页要重读一次 cookie/开关状态
        if (top is Overlay.Login) sourcesVersion++
    }

    /** 一次收掉所有覆盖层（点了队列里的歌之后回到内容页） */
    fun clearOverlays() {
        overlays = emptyList()
    }

    companion object {
        val Saver = listSaver<AppShell, Any>(
            save = { listOf(it.tab.name, it.searchOpen) },
            restore = { AppShell(AppTab.valueOf(it[0] as String), it[1] as Boolean) },
        )
    }
}
