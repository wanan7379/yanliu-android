package com.yanchi.music.data.lyrics

import com.yanchi.music.core.lyrics.LrcParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 时间标签的几种真实变体。
 *
 * 起因：真机 2026-12-27 播放页把 `[00:00.00-1] 作词 : …` 原样画出来（截图）。
 * 网易云 `song/lyric` 对 Marci《Edge of the Knife》(id 3380709639) 只回 130 字符两行，
 * 时间标签带 `-1` 后缀（逐字轨的人声编号），老正则 `\[mm:ss(.xx)?]` 一个都认不出来，
 * 于是整段被当成「无标签行」铺开，credits 也没被剔除。
 */
class LrcTagVariantTest {

    /** 真实原文，一字未改 */
    private val edgeOfTheKnife = """
        [00:00.00-1] 作词 : Marta Cikojevic/David Carriere/Patrick Holland
        [00:00.00-1] 作曲 : Marta Cikojevic/David Carriere/Patrick Holland
    """.trimIndent()

    @Test
    fun creditsOnlyLyricParsesToEmpty() {
        val lines = LrcParser.parse(edgeOfTheKnife)
        assertTrue("只有制作人员行时应解析为空，实际 ${lines.map { it.text }}", lines.isEmpty())
    }

    @Test
    fun minusSuffixTagIsRecognized() {
        val raw = """
            [00:00.00-1] 作词 : 某人
            [00:12.50-1]第一句
            [00:18.00-1]第二句
            [00:24.00-2]合唱句
        """.trimIndent()
        val lines = LrcParser.parse(raw)
        assertEquals(3, lines.size)
        assertEquals(listOf(12_500L, 18_000L, 24_000L), lines.map { it.timeMs })
        assertEquals("第一句", lines[0].text)
        assertEquals("合唱句", lines[2].text)
        assertTrue("标签不该残留", lines.none { it.text.contains('[') })
    }

    @Test
    fun plusSuffixTagIsRecognized() {
        val lines = LrcParser.parse("[00:05.00+2]带加号后缀")
        assertEquals(1, lines.size)
        assertEquals(5_000L, lines[0].timeMs)
        assertEquals("带加号后缀", lines[0].text)
    }

    @Test
    fun inlineAngleTagIsStripped() {
        val raw = """
            [00:12.00]<00:12.00>逐字角标开头
            [00:20.00]中间<00:20.50>夹一个
        """.trimIndent()
        val lines = LrcParser.parse(raw)
        assertEquals(2, lines.size)
        assertEquals("逐字角标开头", lines[0].text)
        assertEquals("中间夹一个", lines[1].text)
    }

    @Test
    fun creditsStillDroppedFromNormalLrc() {
        val raw = """
            [00:00.000] 作词 : A
            [00:00.000] 作曲 : B
            [00:12.340]正文第一句
        """.trimIndent()
        val lines = LrcParser.parse(raw)
        assertEquals(1, lines.size)
        assertEquals("正文第一句", lines[0].text)
    }
}
