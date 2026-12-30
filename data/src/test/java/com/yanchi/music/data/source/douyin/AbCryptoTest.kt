package com.yanchi.music.data.source.douyin

import com.yanchi.music.data.source.douyin.sign.AbCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * `a_bogus` 三个非标准件的自检。
 *
 * 单测锁的是「公式别再被顺手改成标准实现」：
 * - RC4 一旦换回标准 KSA 或正序 S 盒，[rc4 与标准 RC4 必须是两条不同的流] 会先红；
 * - 掩码三组互补，[garble 可逆] 能挡住把掩码抄错的改动；
 * - Base64 换成标准表后必须与 JDK 一致，[换表逻辑] 才能证明查表没写错。
 */
class AbCryptoTest {

    @Test
    fun `rc4 对称且可逆`() {
        val key = byteArrayOf(AbCrypto.RC4_KEY)
        val plain = "a_bogus 载荷 0123456789".toByteArray()
        val enc = AbCrypto.rc4(key, plain)
        assertEquals(plain.size, enc.size)
        assertNotEquals(plain.toList(), enc.toList())
        assertArrayEquals(plain, AbCrypto.rc4(key, enc))
    }

    @Test
    fun `rc4 与标准 RC4 必须是两条不同的流（魔改没被改回去）`() {
        val key = byteArrayOf(AbCrypto.RC4_KEY)
        val data = ByteArray(64) { it.toByte() }
        val ours = AbCrypto.rc4(key, data)
        val standard = standardRc4(key, data)
        assertNotEquals(ours.toList(), standard.toList())
    }

    @Test
    fun `garble 可逆且进位宽一致`() {
        val src = ByteArray(9) { (it * 17 + 3).toByte() }
        var seed = 7
        val garbled = AbCrypto.garble3to4(src) { seed = (seed * 31 + 11) and 0xff; seed }
        assertEquals(12, garbled.size)
        assertArrayEquals(src, AbCrypto.ungarble3to4(garbled))
    }

    @Test
    fun `garble 长度必须是 3 的倍数`() {
        var threw = false
        try {
            AbCrypto.garble3to4(ByteArray(4)) { 0 }
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue("长度不合法要直接抛，不要静默补零", threw)
    }

    @Test
    fun `garble 注入的随机字节不影响还原`() {
        val src = byteArrayOf(0x00, 0x7f, 0xFF.toByte())
        val a = AbCrypto.garble3to4(src) { 0x00 }
        val b = AbCrypto.garble3to4(src) { 0xFF }
        assertNotEquals(a.toList(), b.toList())
        assertArrayEquals(src, AbCrypto.ungarble3to4(a))
        assertArrayEquals(src, AbCrypto.ungarble3to4(b))
    }

    @Test
    fun `标准表下与 JDK Base64 逐字节一致`() {
        for (n in intArrayOf(0, 1, 2, 3, 4, 5, 31, 32, 33, 100)) {
            val data = ByteArray(n) { (it * 7 + 1).toByte() }
            val expect = Base64.getEncoder().withoutPadding().encodeToString(data)
            assertEquals("n=$n", expect, AbCrypto.base64(data))
            assertArrayEquals(data, AbCrypto.base64Decode(expect))
        }
    }

    @Test
    fun `换表后能编能解，且与标准表结果不同`() {
        val table = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-_"
        val data = "hello a_bogus".toByteArray()
        val ours = AbCrypto.base64(data, table)
        assertNotEquals(AbCrypto.base64(data), ours)
        assertArrayEquals(data, AbCrypto.base64Decode(ours, table))
    }

    @Test
    fun `表不合法要直接抛`() {
        var threw = false
        try {
            AbCrypto.base64(byteArrayOf(1), "short")
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertNull("表外的字符解不出来要回 null", AbCrypto.base64Decode("%%%"))
    }

    /** 标准 RC4（正序 S 盒 + 标准 KSA），只用来证明我们的变体不是标准实现 */
    private fun standardRc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xff)) and 0xff
            val t = s[i]; s[i] = s[j]; s[j] = t
        }
        var i = 0
        j = 0
        val out = ByteArray(data.size)
        for (k in data.indices) {
            i = (i + 1) and 0xff
            j = (j + s[i]) and 0xff
            val t = s[i]; s[i] = s[j]; s[j] = t
            out[k] = (data[k].toInt() xor s[(s[i] + s[j]) and 0xff]).toByte()
        }
        return out
    }
}
