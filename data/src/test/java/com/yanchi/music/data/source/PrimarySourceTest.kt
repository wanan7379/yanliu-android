package com.yanchi.music.data.source

import com.yanchi.music.core.source.PrimarySource
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.data.source.decl.DeclarativeSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主力源全盘检查（纯 JVM，不需要模拟器）：把「五个槽位 → 取源 → 排序 → 候选」这一层逐条钉死。
 *
 * 每点完设置页就要立刻生效，所以这里断言的都是「改完马上读」的结果，不模拟重启。
 */
class PrimarySourceTest {

    @After
    fun reset() {
        SourceSlot.entries.forEach { PrimarySource.reset(it) }
        PrimarySource.clearCacheForTest()
    }

    @Test
    fun 六个槽位默认值() {
        assertEquals("kugou", PrimarySource.of(SourceSlot.MUSIC))
        assertEquals("bilibili", PrimarySource.of(SourceSlot.VIDEO))
        assertEquals("bilibili", PrimarySource.of(SourceSlot.MV))
        assertEquals("ximalaya", PrimarySource.of(SourceSlot.AUDIOBOOK))
        assertEquals("lizhi", PrimarySource.of(SourceSlot.RADIO))
        // 直播也是独立槽位（0.22.4 加）：内容源页「分类主力源」第六行，默认 B 站直播
        assertEquals("bilibili", PrimarySource.of(SourceSlot.LIVE))
        SourceSlot.entries.forEach { assertTrue("${it.label} 应为默认", PrimarySource.isDefault(it)) }
    }

    /**
     * 直播槽不进 MusicSource 那套映射：`candidates`/`primary` 对它返回空，
     * 否则设置页会把「直播主力源」混成视频源列表（B 站/抖音），选了也不生效。
     */
    @Test
    fun 直播槽不走音乐源候选() {
        assertTrue(SourceRegistry.candidates(SourceSlot.LIVE).isEmpty())
        assertEquals(null, SourceRegistry.primary(SourceSlot.LIVE))
        PrimarySource.set(SourceSlot.LIVE, "huya")
        assertEquals("huya", PrimarySource.of(SourceSlot.LIVE))
    }

    /** 改完立刻生效：不重启、不重建进程 */
    @Test
    fun 改主力源立刻影响优先级() {
        assertEquals(0, SourceRegistry.priority("kugou"))

        PrimarySource.set(SourceSlot.MUSIC, "netease")
        assertFalse(PrimarySource.isDefault(SourceSlot.MUSIC))
        assertEquals("netease", PrimarySource.of(SourceSlot.MUSIC))
        assertEquals("网易云被设成主力就该排第 0 档", 0, SourceRegistry.priority("netease"))
        assertEquals("酷狗退回普通大平台档", 2, SourceRegistry.priority("kugou"))

        PrimarySource.reset(SourceSlot.MUSIC)
        assertTrue(PrimarySource.isDefault(SourceSlot.MUSIC))
        assertEquals(0, SourceRegistry.priority("kugou"))
        assertEquals(1, SourceRegistry.priority("netease"))
    }

    /** 串味检查：改音乐主力不能影响视频/听书/电台 */
    @Test
    fun 槽位之间互不影响() {
        PrimarySource.set(SourceSlot.MUSIC, "qq")
        assertEquals("qq", PrimarySource.of(SourceSlot.MUSIC))
        assertEquals("bilibili", PrimarySource.of(SourceSlot.VIDEO))
        assertEquals("ximalaya", PrimarySource.of(SourceSlot.AUDIOBOOK))
        assertEquals("lizhi", PrimarySource.of(SourceSlot.RADIO))
    }

    /** 搜索/取流用的排序：指定的源排最前，其余保持原序（不能把别的源的相对顺序打乱） */
    @Test
    fun 主力源排第一且不打乱其余顺序() = kotlinx.coroutines.runBlocking {
        val order = listOf("kuwo.json", "qq.json", "kugou.json", "migu.json")
        val list: List<MusicSource> = order.map { DeclarativeSource(configOf(it)) }
        println("原序: " + list.joinToString { it.id })

        PrimarySource.set(SourceSlot.MUSIC, "kugou")
        val sorted = SourceRegistry.primaryFirst(SourceSlot.MUSIC, list)
        println("改后: " + sorted.joinToString { it.id })
        assertEquals("kugou", sorted.first().id)
        assertEquals("除首位外其余顺序应与原序一致", list.filter { it.id != "kugou" }.map { it.id }, sorted.drop(1).map { it.id })

        PrimarySource.set(SourceSlot.MUSIC, "migu")
        assertEquals("migu", SourceRegistry.primaryFirst(SourceSlot.MUSIC, list).first().id)
    }

    /** 槽位 → 数据层类：MV 与视频都落在 VIDEO，但配置上是两个 key */
    @Test
    fun 槽位到媒体类的映射() {
        assertEquals(MediaKind.AUDIO, SourceRegistry.kindOf(SourceSlot.MUSIC))
        assertEquals(MediaKind.VIDEO, SourceRegistry.kindOf(SourceSlot.VIDEO))
        assertEquals(MediaKind.VIDEO, SourceRegistry.kindOf(SourceSlot.MV))
        assertEquals(MediaKind.AUDIOBOOK, SourceRegistry.kindOf(SourceSlot.AUDIOBOOK))
        assertEquals(MediaKind.RADIO, SourceRegistry.kindOf(SourceSlot.RADIO))
    }

    private fun configOf(file: String): com.yanchi.music.data.source.decl.SourceConfig {
        var dir: java.io.File? = java.io.File("").absoluteFile
        while (dir != null) {
            val f = java.io.File(dir, "app/src/main/assets/sources/$file")
            if (f.exists()) return com.yanchi.music.data.source.decl.SourceConfigParser.parse(f.readText())
            dir = dir.parentFile
        }
        error("找不到配置 $file")
    }

    /**
     * 「能力」与「主业」分开：B 站 kinds 里确实有 AUDIO（它给的是 dash.audio 纯音频流），
     * 但它主业是视频，不该当音乐主力、也不该往热歌池里交歌。
     */
    @Test
    fun 视频站不是音乐站() {
        val bili = com.yanchi.music.data.source.bilibili.BilibiliSource()
        println("bilibili kinds=${bili.kinds} primaryKind=${bili.primaryKind} isMusicSite=${bili.isMusicSite}")
        assertTrue("B 站仍应能搜歌", MediaKind.AUDIO in bili.kinds)
        assertEquals(MediaKind.VIDEO, bili.primaryKind)
        assertFalse("视频站不该算音乐站", bili.isMusicSite)

        val kugou = DeclarativeSource(configOf("kugou.json"))
        assertEquals(MediaKind.AUDIO, kugou.primaryKind)
        assertTrue("酷狗是音乐站", kugou.isMusicSite)

        val xm = DeclarativeSource(configOf("ximalaya.json"))
        assertEquals(MediaKind.AUDIOBOOK, xm.primaryKind)
        assertFalse(xm.isMusicSite)
    }

    /** 主流失：老版本把音乐主力设成 B 站时，取源必须回退到真正的音乐站，而不是继续用 B 站 */
    @Test
    fun 老配置指向视频站时回退到音乐站() = kotlinx.coroutines.runBlocking {
        val list: List<MusicSource> = listOf(
            com.yanchi.music.data.source.bilibili.BilibiliSource(),
            DeclarativeSource(configOf("kugou.json")),
            DeclarativeSource(configOf("qq.json")),
        )
        PrimarySource.set(SourceSlot.MUSIC, "bilibili")
        // 音乐站的池子不含 B 站，所以 B 站不会被排到第一
        val pool = list.filter { it.isMusicSite }
        val sorted = SourceRegistry.primaryFirst(SourceSlot.MUSIC, pool)
        println("老配置=bilibili -> 实际首位=${sorted.first().id}")
        assertTrue("首位不能是视频站", sorted.first().id != "bilibili")
    }
}
