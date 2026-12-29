package com.yanchi.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.MvStream
import com.yanchi.music.ui.screens.mv.MvSocialUi
import com.yanchi.music.ui.screens.mv.MvSocialActions
import com.yanchi.music.ui.theme.Palette

/**
 * 底部导航「视频」这一栏：上下滑全屏视频流，一屏一条。
 *
 * 数据由 MusicViewModel 的 loadVideo 提供：B 站综合热门先出，抖音推荐流在后面现签并入。
 * 两条来源的 id 已经去重（同 id 或同「标题|作者」）。
 *
 * 播放方式照抖音：**滑到哪一条就自己播哪一条**，不用先点开播放页。
 * 直链要现解析（B 站 playurl 1–2 秒），所以翻页时同时预取下一屏。
 */
@Composable
fun VideoScreen(
    video: List<MvItem>,
    loading: Boolean,
    error: String?,
    onOpen: (MvItem) -> Unit,
    /** 带播放位置进全屏：从视频流点进去时把当前位置交出去，全屏页接着放 */
    onOpenAt: (MvItem, Long) -> Unit = { mv, _ -> onOpen(mv) },
    /** 每条看到哪儿了（切走/进全屏再回来接着放） */
    startPosOf: (String) -> Long = { 0L },
    onSavePos: (String, Long) -> Unit = { _, _ -> },
    /** 上次停在第几条 */
    startPage: Int = 0,
    onSavePage: (Int) -> Unit = {},
    onLoad: () -> Unit,
    onLoadMore: () -> Unit,
    /** 每条视频现解析出来的直链（VM 里按 id 缓存） */
    streams: Map<String, MvStream> = emptyMap(),
    /** 当前屏要播了，去要它的直链 */
    onNeedStream: (MvItem) -> Unit = {},
    /** 当前这条要弹幕/评论：只在真正播的那条上要，别给后面 4 条都打接口 */
    onNeedSocial: (MvItem) -> Unit = {},
    /** 哪几条没取到直链（id -> 原因） */
    streamsError: Map<String, com.yanchi.music.ui.Notice> = emptyMap(),
    /** 取不到时点一下重试 */
    onRetryStream: (MvItem) -> Unit = {},
    /** 直链在播的时候坏了（403/过期），交回 VM 扔掉缓存，列表会跳过它 */
    onStreamBroken: (MvItem) -> Unit = {},
    /** 起不来时换下一个节点，true = 换了可以接着试 */
    onFailoverStream: (MvItem) -> Boolean = { false },
    /** 此刻全屏播放页是否开着：只有从播放页回来才需要对齐它回传的位置 */
    playerOpen: Boolean = false,
    /** 这一页此刻是否真的在当前页面上（被全屏播放页/别的页面盖住就是 false）。
     *  不在页面上时一律暂停，回到前台也别接着响——这就是「进了播放页还在后台续播」的病根。 */
    active: Boolean = true,
    /** 弹幕 / 评论：和播放页共用同一份状态，不另开一套 */
    social: MvSocialUi = MvSocialUi(),
    socialActions: MvSocialActions = MvSocialActions(),
    /** 点左上角头像进 UP 主主页（现在只有 B 站能给 mid；抖音接入后同位置复用） */
    onOpenAuthor: (MvItem) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // 首次进来（列表还空）才拉一次；已经有列表就复用，不然正在看的那条会被刷掉、退回第一条重播
    LaunchedEffect(Unit) {
        if (video.isEmpty()) onLoad()
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (video.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loading) {
                    CircularProgressIndicator(
                        color = Palette.Amber,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(26.dp),
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            error ?: "视频流还没取到",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "点这里重试",
                            fontSize = 13.sp,
                            color = Palette.Amber,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onLoad() }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        } else {
            VideoPagerList(
                video = video,
                streams = streams,
                streamsError = streamsError,
                onOpen = onOpenAt,
                startPosOf = startPosOf,
                onSavePos = onSavePos,
                startPage = startPage,
                onSavePage = onSavePage,
                onLoadMore = onLoadMore,
                onNeedStream = onNeedStream,
                onNeedSocial = onNeedSocial,
                onRetryStream = onRetryStream,
                onStreamBroken = onStreamBroken,
                onFailoverStream = onFailoverStream,
                active = active,
                playerOpen = playerOpen,
                social = social,
                socialActions = socialActions,
                onOpenAuthor = onOpenAuthor,
            )
        }

        // 关键词入口在设置里配，这里只留一条提示：看到的是关键词结果、点一下能回推荐
    }
}
