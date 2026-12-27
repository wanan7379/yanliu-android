package com.yanchi.music.data.source.netease

import com.yanchi.music.core.lyrics.LrcParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 双语歌词：原文一份 LRC、译文一份 LRC，按时间戳对齐成「一行带译文」。
 *
 * 这里的原文/译文取自 2026-12-27 网易云 `tlyric` 的真实形状：
 * 两份完整 LRC、时间戳基本逐字相同，偶尔差十几毫秒。
 */
class LyricBilingualTest {

    private val raw = """
        [00:00.000] 作词 : A
        [00:12.340]Hello darkness my old friend
        [00:17.100]I've come to talk with you again
        [00:22.500]Because a vision softly creeping
    """.trimIndent()

    private val tr = """
        [00:12.370]你好 黑暗 我的老朋友
        [00:17.110]我又来和你交谈
        [00:22.490]因为有一种幻觉悄悄袭来
    """.trimIndent()

    @Test
    fun translationAlignsToMainLines() {
        val lines = LrcParser.parse(raw, tr)
        assertEquals(3, lines.size)          // 作词那行被剔除
        assertEquals("Hello darkness my old friend", lines[0].text)
        assertEquals("你好 黑暗 我的老朋友", lines[0].translation)
        assertEquals("我又来和你交谈", lines[1].translation)
        assertEquals("因为有一种幻觉悄悄袭来", lines[2].translation)
    }

    @Test
    fun withoutTranslationNothingChanges() {
        val lines = LrcParser.parse(raw)
        assertEquals(3, lines.size)
        assertTrue(lines.all { it.translation == null })
    }

    @Test
    fun tooFarApartIsNotForced() {
        // 差 3 秒就不该硬塞——宁可不显示，也不要把上一句翻译到这一行
        val far = "[00:15.500]完全对不上的时间"
        val lines = LrcParser.parse(raw, far)
        assertNull(lines[0].translation)
    }

    @Test
    fun duplicateOfOriginalIsDropped() {
        // 有的站把原文抄一份进 tlyric，这种「翻译」等于没有
        val same = "[00:12.340]Hello darkness my old friend"
        val lines = LrcParser.parse(raw, same)
        assertNull(lines[0].translation)
    }

    @Test
    fun missingMainDoesNotCrash() {
        assertTrue(LrcParser.parse(null, tr).isEmpty())
        assertTrue(LrcParser.parse("", tr).isEmpty())
    }
}
