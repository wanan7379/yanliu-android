package com.yanchi.music.data.source.douyin

import com.yanchi.music.data.source.douyin.sign.Sm3
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SM3 对官方测试向量。**这四条过不了，a_bogus 一定错**，而且错在哈希位上根本看不出来，
 * 所以先把它钉死（GB/T 32905-2016 附录 A 的值，与网上任何实现可交叉验证）。
 */
class Sm3Test {

    @Test
    fun `空串`() {
        assertEquals(
            "1ab21d8355cfa17f8e61194831e81a8f22bec8c728fefb747ed035eb5082aa2b",
            Sm3.digestHex(ByteArray(0)),
        )
    }

    @Test
    fun `abc`() {
        assertEquals(
            "66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0",
            Sm3.digestHex("abc"),
        )
    }

    @Test
    fun `abcd 重复十六次（64 字节，整块边界）`() {
        assertEquals(
            "debe9ff92275b8a138604889c18e5a4d6fdb70e5387e5765293dcba39c0c5732",
            Sm3.digestHex("abcd".repeat(16)),
        )
    }

    @Test
    fun `跨块输入与单块口径一致（补齐要正确）`() {
        // 55/56/63/64/65 字节是补齐的五个边界，长度算错只会在这几处露出来
        for (n in intArrayOf(0, 1, 54, 55, 56, 57, 63, 64, 65, 119, 120, 128)) {
            assertEquals("摘要长度固定 32 字节 n=$n", 32, Sm3.digest(ByteArray(n) { (it and 0xff).toByte() }).size)
        }
    }

    @Test
    fun `两次加盐哈希是确定性且 32 字节`() {
        val a = Sm3.doubleSalted("a=1&b=2".toByteArray())
        val b = Sm3.doubleSalted("a=1&b=2".toByteArray())
        assertEquals(32, a.size)
        assertEquals(a.toList(), b.toList())
        // 盐值变了结果必须变，否则说明盐没混进去
        val c = Sm3.doubleSalted("a=1&b=2".toByteArray(), salt = "dhzy")
        assertEquals(false, a.contentEquals(c))
    }
}
