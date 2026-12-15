package com.yanchi.music.data.source.bilibili

/**
 * B 站弹幕的真实数据源：`x/v2/dm/web/seg.so`（protobuf），不是老的 `dm/list.so`（XML）。
 *
 * 为什么换：0.18.6 的复核结论（2026-12-15）——XML 接口里**没有**任何扩展字段，
 * 一条弹幕只有「出现秒/模式/字号/颜色/正文」；而 seg.so 的 `DanmakuElem` 还带
 * `action`（`picture:i0.hdslb.com/bfs/...png`）和字段 22 的图片元数据 JSON。
 * B 站现在的「表情弹幕」（`[前方高能]` 这类）就是走 action 发图片，不再有 `[doge]` 文本码。
 * 实测 8 个热门视频 4,515 条：字段 10（action）出现 18 次、字段 22 出现 16 次，
 * content 里 `[doge]` 出现 **0 次** —— 所以照着 382 码表找表情这条路线本身就不成立。
 *
 * 实现口径：只解析要用的三个字段，不引 protobuf 库。一种消息手写 80 行，比引一个
 * 会改代码生成流程的依赖划算，而且这里必须容错（B 站会加字段，遇到未知字段就跳过）。
 *
 * 字段号全部来自实测 dump，不是抄文档：
 * ```
 * DanmakuElem: 1=id(varint) 2=progress(varint,ms) 3=mode 4=fontsize 5=color
 *              6=midHash 7=content(string) 8=ctime 9=weight 10=action(string)
 *              12=idStr 13=attr 15=animation 20/21/22=扩展 25/26/27=池信息
 * DmSegMobileReply: 1=repeated DanmakuElem 2=state 3=ai_flag
 * ```
 */
internal object DanmakuProto {

    /** [imageUrl] 非空表示这条是图片弹幕，文字部分原样保留（图没下下来时退回文字） */
    data class Elem(val timeMs: Long, val text: String, val imageUrl: String? = null)

    fun parseSegment(buf: ByteArray): List<Elem> {
        val out = ArrayList<Elem>(900)
        var p = 0
        while (p < buf.size) {
            val tag = readVarint(buf, p) ?: break
            val t = tag.first
            p = tag.second
            val no = (t shr 3).toInt()
            val wt = (t and 7).toInt()
            if (wt == 2) {
                val len = readVarint(buf, p) ?: break
                val start = len.second
                val end = start + len.first.toInt()
                if (end > buf.size || end < start) break
                if (no == 1) {
                    parseElem(buf, start, end)?.let { out += it }
                }
                p = end
            } else {
                p = skip(buf, p, wt) ?: break
            }
        }
        return out
    }

    private fun parseElem(buf: ByteArray, start: Int, end: Int): Elem? {
        var p = start
        var progressMs = -1L
        var text = ""
        var action = ""
        while (p < end) {
            val tag = readVarint(buf, p) ?: break
            val t = tag.first
            p = tag.second
            val no = (t shr 3).toInt()
            val wt = (t and 7).toInt()
            if (wt == 2) {
                val len = readVarint(buf, p) ?: break
                val s = len.second
                val e = s + len.first.toInt()
                if (e > end || e < s) break
                when (no) {
                    7 -> text = buf.copyOfRange(s, e).toString(Charsets.UTF_8)
                    10 -> action = buf.copyOfRange(s, e).toString(Charsets.UTF_8)
                }
                p = e
            } else {
                if (wt == 0 && no == 2) {
                    val v = readVarint(buf, p) ?: break
                    progressMs = v.first
                    p = v.second
                } else {
                    p = skip(buf, p, wt) ?: break
                }
            }
        }
        if (progressMs < 0) return null
        val img = imageUrlOf(action)
        // 图片弹幕的文字就是 `[前方高能]` 这类标记；没有正文也没有图的一条没意义
        if (text.isBlank() && img == null) return null
        return Elem(progressMs, text, img)
    }

    /** `picture:i0.hdslb.com/bfs/x.png` -> `https://i0.hdslb.com/bfs/x.png` */
    private fun imageUrlOf(action: String): String? {
        if (!action.startsWith("picture:")) return null
        val raw = action.removePrefix("picture:").trim()
        if (raw.isEmpty()) return null
        return if (raw.startsWith("http")) raw
        else if (raw.startsWith("//")) "https:$raw"
        else "https://$raw"
    }

    private fun readVarint(b: ByteArray, from: Int): Pair<Long, Int>? {
        var p = from
        var shift = 0
        var v = 0L
        while (p < b.size) {
            val c = b[p].toInt() and 0xFF
            p++
            v = v or ((c and 0x7F).toLong() shl shift)
            if (c and 0x80 == 0) return v to p
            shift += 7
            if (shift > 63) return null
        }
        return null
    }

    private fun skip(b: ByteArray, p: Int, wt: Int): Int? = when (wt) {
        0 -> readVarint(b, p)?.second
        1 -> if (p + 8 <= b.size) p + 8 else null
        5 -> if (p + 4 <= b.size) p + 4 else null
        2 -> null // 调用方已经单独处理 length-delimited
        else -> null
    }
}
