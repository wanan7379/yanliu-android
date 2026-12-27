package com.yanchi.music.core.bridge

/**
 * `console.log` 分片协议的另一半：把收到的片段拼回原文。
 *
 * **序号是 0 起的**（`JSB|总片数` + `JS|序号|总片数|内容`，序号从 0 开始）。
 * 这里曾经写成 `(1..want)`，于是：
 * - 结果不超过 4,000 字节（只有第 0 片）→ 拼接得到**空字符串**，报「0 字节」，上层再报「返回的不是数组」；
 * - 结果超过 4,000 字节 → 丢掉开头那 4,000 字节，JSON 解析必然失败。
 * 也就是说这个通道从落地起就没拼对过一次，只是失败表现长得像「站点不给数据」。
 *
 * 缺任何一片都返回 null，**不拼半截当结果**：半截 JSON 只会把错误推到更远的地方。
 */
object JsChunks {

    /** 单片大小上限，与 JS 侧 `CH` 保持一致 */
    const val CHUNK = 4_000

    /** 片数：空内容也算一片（与原协议一致，`Math.max(1, …)`） */
    fun count(length: Int): Int = maxOf(1, (length + CHUNK - 1) / CHUNK)

    /**
     * @param want 总片数，来自 `JSB|n`；<= 0 视为还没收到声明
     * @return 拼好的文本；缺片或 want 未声明返回 null
     */
    fun join(want: Int, parts: Map<Int, String>): String? {
        if (want <= 0) return null
        val sb = StringBuilder(want * CHUNK)
        for (i in 0 until want) {
            val seg = parts[i] ?: return null
            sb.append(seg)
        }
        return sb.toString()
    }

    /** 是否已经收齐，用于「来了就拼、缺片就等」的判断 */
    fun complete(want: Int, parts: Map<Int, String>): Boolean =
        want > 0 && (0 until want).all { it in parts }
}
