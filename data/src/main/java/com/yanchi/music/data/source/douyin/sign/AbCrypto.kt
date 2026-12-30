package com.yanchi.music.data.source.douyin.sign

/**
 * `a_bogus` 用到的三个非标准编解码件。**每一件的参数都是实打实从 bdms 逆向资料里抄下来的**，
 * 不是「看着像」的猜测；猜错任何一处，解出来就是乱码，而且不会报错——所以每件都配了单测。
 *
 * 1. [rc4]：bdms 版 RC4。两处魔改（标准实现照抄会解出乱码）：
 *    - S 盒初始化为**倒序** `[255, 254, … 0]`；
 *    - KSA 的 j 递推多了 `j * S[i]`：`j = (j * S[i] + j + key[i % n]) & 0xff`。
 *    - PRGA 与标准一致。密钥是单字节 `0xD3`。
 * 2. [garble3to4]：每 3 字节注入 1 个随机字节扩成 4 字节，三组掩码互补（A|B = 0xFF），
 *    所以第 4 字节里藏着三个原始字节各一部分，[ungarble3to4] 能无损还原。
 * 3. [base64]/[base64Decode]：查表可换。bdms 的 `s3`（UA 预处理）与 `s4`（最终输出）
 *    只是两张不同的字母表，算法与标准 Base64 相同。
 *
 * **这里不含 2→4 的版本号混淆**：资料只说了「掩码 0xAA/0x55、2 字节→4 字节」，
 * 没给公式，按「不硬造」的规矩留空，等有真实样本再补。
 */
object AbCrypto {

    /** bdms 的 RC4 单字节密钥 */
    const val RC4_KEY: Byte = 0xD3.toByte()

    // 互补掩码对：A|B = C|D = E|F = 0xFF
    const val MASK_A = 145
    const val MASK_B = 110
    const val MASK_C = 66
    const val MASK_D = 189
    const val MASK_E = 44
    const val MASK_F = 211

    /**
     * bdms 版 RC4（对称：加密与解密同一个函数）。
     * [key] 为空时抛 [IllegalArgumentException]——空密钥会静默产出垃圾。
     */
    fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        require(key.isNotEmpty()) { "RC4 密钥不能为空" }
        val s = IntArray(256) { 255 - it }
        var j = 0
        for (i in 0 until 256) {
            j = (j * s[i] + j + (key[i % key.size].toInt() and 0xff)) and 0xff
            val t = s[i]
            s[i] = s[j]
            s[j] = t
        }
        var i = 0
        j = 0
        val out = ByteArray(data.size)
        for (k in data.indices) {
            i = (i + 1) and 0xff
            j = (j + s[i]) and 0xff
            val t = s[i]
            s[i] = s[j]
            s[j] = t
            out[k] = (data[k].toInt() xor s[(s[i] + s[j]) and 0xff]).toByte()
        }
        return out
    }

    /**
     * 3 字节 → 4 字节。`data.size` 必须是 3 的倍数（调用方自己补齐），
     * 每次要一个 `0..255` 的随机字节，由 [nextRandom] 提供以便单测复现。
     */
    fun garble3to4(data: ByteArray, nextRandom: () -> Int): ByteArray {
        require(data.size % 3 == 0) { "garble3to4 需要 3 的倍数长度，实际 ${data.size}" }
        val out = ByteArray(data.size / 3 * 4)
        var o = 0
        var i = 0
        while (i < data.size) {
            val r = nextRandom() and 0xff
            val b0 = data[i].toInt() and 0xff
            val b1 = data[i + 1].toInt() and 0xff
            val b2 = data[i + 2].toInt() and 0xff
            out[o++] = ((r and MASK_A) or (b0 and MASK_B)).toByte()
            out[o++] = ((r and MASK_C) or (b1 and MASK_D)).toByte()
            out[o++] = ((r and MASK_E) or (b2 and MASK_F)).toByte()
            out[o++] = ((b0 and MASK_A) or (b1 and MASK_C) or (b2 and MASK_E)).toByte()
            i += 3
        }
        return out
    }

    /** [garble3to4] 的逆。输入必须是 4 的倍数。 */
    fun ungarble3to4(data: ByteArray): ByteArray {
        require(data.size % 4 == 0) { "ungarble3to4 需要 4 的倍数长度，实际 ${data.size}" }
        val out = ByteArray(data.size / 4 * 3)
        var i = 0
        var o = 0
        while (i < data.size) {
            val g0 = data[i].toInt() and 0xff
            val g1 = data[i + 1].toInt() and 0xff
            val g2 = data[i + 2].toInt() and 0xff
            val g3 = data[i + 3].toInt() and 0xff
            out[o++] = ((g0 and MASK_B) or (g3 and MASK_A)).toByte()
            out[o++] = ((g1 and MASK_D) or (g3 and MASK_C)).toByte()
            out[o++] = ((g2 and MASK_F) or (g3 and MASK_E)).toByte()
            i += 4
        }
        return out
    }

    /** 标准 Base64 字母表（单测拿它当参照：换表逻辑对了，结果必须与 `java.util.Base64` 一致） */
    const val STD_TABLE: String =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /**
     * 按 [table] 查表编码。[pad] 为 false 时不补 `=`（bdms 的 s3/s4 都不带 padding）。
     * `table` 必须是 64 个字符，重复或长度不对会抛——查表错位是最难自查的一类 bug。
     */
    fun base64(data: ByteArray, table: String = STD_TABLE, pad: Boolean = false): String {
        require(table.length == 64) { "Base64 表必须是 64 字符，实际 ${table.length}" }
        require(table.toSet().size == 64) { "Base64 表有重复字符" }
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xff
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xff else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xff else 0
            sb.append(table[b0 ushr 2])
            sb.append(table[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (i + 1 < data.size) sb.append(table[((b1 and 0x0f) shl 2) or (b2 ushr 6)]) else sb.append('=')
            if (i + 2 < data.size) sb.append(table[b2 and 0x3f]) else sb.append('=')
            i += 3
        }
        return if (pad) sb.toString() else sb.toString().trimEnd('=')
    }

    /** [base64] 的逆。遇到表外字符（含 padding）返回 null，不抛。 */
    fun base64Decode(text: String, table: String = STD_TABLE): ByteArray? {
        if (table.length != 64) return null
        val clean = text.trimEnd('=')
        val out = java.io.ByteArrayOutputStream(clean.length * 3 / 4)
        var buffer = 0
        var bits = 0
        for (ch in clean) {
            val v = table.indexOf(ch)
            if (v < 0) return null
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }
}
