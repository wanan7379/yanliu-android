package com.yanchi.music.data.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmoteGroupCodecTest {
    private val two = listOf(
        EmoteGroup("1", "小黄脸", listOf("[笑哭]", "[doge]")),
        EmoteGroup("2", "颜文字", listOf("(・ω・)")),
    )

    @Test
    fun `编码再解码保持原样`() {
        val back = EmoteGroupCodec.decode(EmoteGroupCodec.encode(two))
        assertEquals(two, back)
    }

    @Test
    fun `码里带引号反斜杠也不会截断`() {
        val odd = listOf(EmoteGroup("x", "怪\"包\\", listOf("[a\"b]", "[c\\d]")))
        val back = EmoteGroupCodec.decode(EmoteGroupCodec.encode(odd))
        assertEquals(odd, back)
    }

    @Test
    fun `坏 JSON 回空表不抛`() {
        assertTrue(EmoteGroupCodec.decode("{not json").isEmpty())
        assertTrue(EmoteGroupCodec.decode("").isEmpty())
    }

    @Test
    fun `没名字或没码的组被丢掉`() {
        val raw = """[{"id":"1","name":"","codes":["[a]"]},{"id":"2","name":"空包","codes":[]},{"id":"3","name":"好包","codes":["[b]"]}]"""
        val back = EmoteGroupCodec.decode(raw)
        assertEquals(1, back.size)
        assertEquals("好包", back[0].name)
    }
}
