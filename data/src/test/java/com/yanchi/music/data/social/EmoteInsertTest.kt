package com.yanchi.music.data.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmoteInsertTest {
    @Test
    fun `末尾光标插入后光标落在码后面`() {
        val r = insertEmote("你好", 2, 2, "[笑哭]")!!
        assertEquals("你好[笑哭]", r.first)
        assertEquals(6, r.second)
    }

    @Test
    fun `光标在中间插入不吞后面的字`() {
        val r = insertEmote("你好世界", 2, 2, "[笑哭]")!!
        assertEquals("你好[笑哭]世界", r.first)
        assertEquals(6, r.second)
    }

    @Test
    fun `有选区时替换选区而不是追加`() {
        val r = insertEmote("你好世界", 2, 4, "[doge]")!!
        assertEquals("你好[doge]", r.first)
    }

    @Test
    fun `连点两个表情按顺序接上`() {
        val a = insertEmote("", 0, 0, "[笑哭]")!!
        val b = insertEmote(a.first, a.second, a.second, "[doge]")!!
        assertEquals("[笑哭][doge]", b.first)
    }

    @Test
    fun `超过上限一律拒绝且不改原文本`() {
        val long = "字".repeat(497)
        assertNull(insertEmote(long, long.length, long.length, "[笑哭]"))
        // 正好顶到 500 的允许
        val fit = "字".repeat(496)
        val r = insertEmote(fit, fit.length, fit.length, "[笑哭]")!!
        assertEquals(500, r.first.length)
    }

    @Test
    fun `选区序号越界或倒置都不崩`() {
        val r = insertEmote("abc", 99, -5, "[x]")!!
        assertEquals("abc[x]", r.first)
    }

    @Test
    fun `空码不插入`() {
        assertNull(insertEmote("abc", 0, 0, ""))
    }
}
