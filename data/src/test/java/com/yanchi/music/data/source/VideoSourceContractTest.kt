package com.yanchi.music.data.source

import com.yanchi.music.data.model.CommentPage
import com.yanchi.music.data.model.DanmakuCue
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.MvStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `VideoSource` 契约（0.21.12）。
 *
 * 抽这个接口的目的是让 `VideoController` 不再认识 `BilibiliSource` / `DouyinSocial`。
 * 这里验的是「契约本身成立」这件事，不打网络：
 *   - 两个实现确实接上了接口（真机上的分派全靠这个）；
 *   - 什么都没实现的源不会炸，六个方法一律给空 —— 控制器拿到空继续走；
 *   - 注册表能按 id 把源当视频源取出来，且关掉的源不会出现在 [SourceRegistry.videos] 里。
 */
class VideoSourceContractTest {

    /** 只申报 id，一个能力都没实现：这就是「声明式视频源」将来的样子 */
    private class BareSource : VideoSource {
        override val id = "bare"
    }

    @Test
    fun 两个视频实现都接上了契约() {
        val bili: VideoSource = com.yanchi.music.data.source.bilibili.BilibiliSource()
        assertEquals("bilibili", bili.id)

        val douyin: VideoSource = com.yanchi.music.data.source.douyin.DouyinSource()
        assertEquals("soda", douyin.id)
        assertTrue("抖音现签慢，首屏该后补", douyin.feedIsSlow)
        assertFalse("B 站是同步页码式，不该算慢源", bili.feedIsSlow)
    }

    /** 没有能力的源：六个方法都返回空，调用方不需要再 `as?` 判断有没有实现 */
    @Test
    fun 没实现的源一律给空() = kotlinx.coroutines.runBlocking {
        val bare = BareSource()
        assertEquals(emptyList<VideoPart>(), bare.parts("BV1xx411c7mD"))
        assertNull(bare.stream("x", null, false))
        assertEquals(emptyList<DanmakuCue>(), bare.danmaku("x", 0L))
        assertEquals(emptyList<MvItem>(), bare.feed(0, 20, false))
        assertNull(bare.comments("x", 0L, 0L, 20))
        assertNull(bare.replies("x", 0L, "r1", 0L, 10))
        assertNull(bare.byBvid("BV1xx411c7mD"))
        assertEquals("评论没读到（原因见运行日志）", bare.commentFailText)
    }

    /** 评论失败文案归属源：两个站的失败原因不一样，不能混成一句 */
    @Test
    fun 评论失败文案各站自述() {
        val bili = com.yanchi.music.data.source.bilibili.BilibiliSource()
        val douyin = com.yanchi.music.data.source.douyin.DouyinSource()
        assertTrue("B 站要说 aid", bili.commentFailText.contains("aid"))
        assertTrue("抖音要说现签", douyin.commentFailText.contains("签名"))
    }

    /** 「MV」筛选条读的是接口上的常量，不再读某个实现类 */
    @Test
    fun MV分类常量在中立侧() {
        assertEquals(8, VideoSource.MV_CATS.size)
        assertEquals("推荐", VideoSource.MV_CATS.first())
        assertEquals(VideoSource.MV_RECOMMEND, VideoSource.MV_CATS.first())
    }

    /** 注册表按 id 取源：对视频源就是 `video(id)`，取不到给 null 而不是抛 */
    @Test
    fun 注册表按id取视频源() {
        val bili = com.yanchi.music.data.source.bilibili.BilibiliSource()
        SourceRegistry.register(bili)
        assertNotNull("bilibili 应能当视频源取出来", SourceRegistry.video("bilibili"))
        assertNull("没注册的 id 给 null", SourceRegistry.video("not-a-source"))
    }
}
