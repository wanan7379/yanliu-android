package com.yanchi.music.data.source.douyin.sign

/**
 * SM3（GB/T 32905-2016）纯 Kotlin 实现。**没有第三方依赖**，JVM 与 Android 同一份代码。
 *
 * 为什么要自己写：bdms 的 `a_bogus` 用 SM3 做两轮哈希（盐 `dhzx`），项目里没有现成的
 * SM3，也不想为了一个哈希引 bouncycastle —— 那套包 3 MB，还要处理 Android 与 JVM 的
 * provider 差异。
 *
 * 口径：标准 SM3，输入字节、输出 32 字节。`digestHex` 只给日志与单测用。
 * 测试向量见 `Sm3Test`（"abc"、"abcd"×16、"a"×64、空串四条官方值）。
 */
object Sm3 {

    private val IV = intArrayOf(
        0x7380166f,
        0x4914b2b9,
        0x172442d7,
        0xda8a0600.toInt(),
        0xa96f30bc.toInt(),
        0x163138aa,
        0xe38dee4d.toInt(),
        0xb0fb0e4e.toInt(),
    )

    fun digest(input: ByteArray): ByteArray {
        val msg = pad(input)
        val v = IV.copyOf()
        var off = 0
        while (off < msg.size) {
            compress(v, msg, off)
            off += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i * 4] = (v[i] ushr 24).toByte()
            out[i * 4 + 1] = (v[i] ushr 16).toByte()
            out[i * 4 + 2] = (v[i] ushr 8).toByte()
            out[i * 4 + 3] = v[i].toByte()
        }
        return out
    }

    fun digest(text: String): ByteArray = digest(text.toByteArray(Charsets.UTF_8))

    fun digestHex(input: ByteArray): String = digest(input).toHex()

    fun digestHex(text: String): String = digestHex(text.toByteArray(Charsets.UTF_8))

    /** 两次 SM3 加盐，`a_bogus` 里 url/body 用的就是这个（盐值来自 bdms 常量池） */
    fun doubleSalted(data: ByteArray, salt: String = "dhzx"): ByteArray =
        digest(digest(data) + salt.toByteArray(Charsets.UTF_8))

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val n = b.toInt() and 0xff
            sb.append("0123456789abcdef"[n ushr 4]).append("0123456789abcdef"[n and 0x0f])
        }
        return sb.toString()
    }

    private fun pad(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8
        var padLen = 64 - ((input.size + 9) % 64)
        if (padLen == 64) padLen = 0
        val out = ByteArray(input.size + 1 + padLen + 8)
        input.copyInto(out)
        out[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            out[out.size - 1 - i] = ((bitLen ushr (8 * i)) and 0xff).toByte()
        }
        return out
    }

    private fun compress(v: IntArray, block: ByteArray, off: Int) {
        val w = IntArray(68)
        for (i in 0 until 16) {
            val p = off + i * 4
            w[i] = ((block[p].toInt() and 0xff) shl 24) or
                ((block[p + 1].toInt() and 0xff) shl 16) or
                ((block[p + 2].toInt() and 0xff) shl 8) or
                (block[p + 3].toInt() and 0xff)
        }
        for (j in 16 until 68) {
            w[j] = p1(w[j - 16] xor w[j - 9] xor Integer.rotateLeft(w[j - 3], 15)) xor
                Integer.rotateLeft(w[j - 13], 7) xor w[j - 6]
        }

        var a = v[0]
        var b = v[1]
        var c = v[2]
        var d = v[3]
        var e = v[4]
        var f = v[5]
        var g = v[6]
        var h = v[7]

        for (j in 0 until 64) {
            val t = if (j < 16) 0x79cc4519 else 0x7a879d8a
            val a12 = Integer.rotateLeft(a, 12)
            val ss1 = Integer.rotateLeft(a12 + e + Integer.rotateLeft(t, j % 32), 7)
            val ss2 = ss1 xor a12
            val tt1 = ff(a, b, c, j) + d + ss2 + (w[j] xor w[j + 4])
            val tt2 = gg(e, f, g, j) + h + ss1 + w[j]
            d = c
            c = Integer.rotateLeft(b, 9)
            b = a
            a = tt1
            h = g
            g = Integer.rotateLeft(f, 19)
            f = e
            e = p0(tt2)
        }

        v[0] = v[0] xor a
        v[1] = v[1] xor b
        v[2] = v[2] xor c
        v[3] = v[3] xor d
        v[4] = v[4] xor e
        v[5] = v[5] xor f
        v[6] = v[6] xor g
        v[7] = v[7] xor h
    }

    private fun ff(x: Int, y: Int, z: Int, j: Int): Int =
        if (j < 16) x xor y xor z else (x and y) or (x and z) or (y and z)

    private fun gg(x: Int, y: Int, z: Int, j: Int): Int =
        if (j < 16) x xor y xor z else (x and y) or (x.inv() and z)

    private fun p0(x: Int): Int = x xor Integer.rotateLeft(x, 9) xor Integer.rotateLeft(x, 17)

    private fun p1(x: Int): Int = x xor Integer.rotateLeft(x, 15) xor Integer.rotateLeft(x, 23)
}
