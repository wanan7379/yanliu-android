package com.yanchi.music.core.crypto

/**
 * 咪咕接口的响应加密：响应体以 AB CD 01 开头（或带 signature: 1 头）时为滚动异或。
 * 算法与 musicdl 的 MiguMusicClient._decryptresp 一致：
 *   seed = raw[3]; 明文[i] = (raw[4+i] + seed - KEY[i % len]) & 0xFF
 */
object MiguCrypto {
    private val KEY = "Jk8qzuePiJ1qE3mDYhLQ3T73DtDoAhLP".toByteArray(Charsets.US_ASCII)
    private val MAGIC = byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 0x01)

    fun decode(body: ByteArray, signature: String?): ByteArray {
        val encrypted = signature == "1" ||
            (body.size >= 4 && body[0] == MAGIC[0] && body[1] == MAGIC[1] && body[2] == MAGIC[2])
        if (!encrypted || body.size < 5) return body

        val seed = body[3].toInt() and 0xFF
        val out = ByteArray(body.size - 4)
        for (i in out.indices) {
            val b = body[4 + i].toInt() and 0xFF
            val k = KEY[i % KEY.size].toInt() and 0xFF
            out[i] = ((b + seed - k) and 0xFF).toByte()
        }
        return out
    }
}
