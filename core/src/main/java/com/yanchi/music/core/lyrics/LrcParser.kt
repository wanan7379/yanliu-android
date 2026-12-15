package com.yanchi.music.core.lyrics

/** 一行歌词。timeMs 为这一行开始的时间点 */
data class LyricLine(val timeMs: Long, val text: String)

/**
 * LRC 解析。兼容 [mm:ss]、[mm:ss.x]、[mm:ss.xx]、[mm:ss.xxx]，
 * 一行多个时间标签（重复句）会展开成多条；元信息行（[ti:] 等）与空行丢弃。
 *
 * 真实曲库里有大量「不规范 LRC」：正文段落没有时间标签，整段挤成一行。
 * 直接丢会只剩开头两句；直接塞成一行会在界面上变成一大团。
 * 所以这里给无标签的行按估算时间铺开：夹在两段时间戳之间就均分，
 * 落在末尾就从最后一个时间戳起每 4 秒递推。
 */
object LrcParser {
    private val TAG = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val META = Regex("""^\[[a-zA-Z]{2,}:.*]""")

    /** 歌词里夹带的制作人员行，汽水那种歌词页不显示，这里一并剔除 */
    private val CREDITS = Regex(
        """^\s*(作词|作曲|编曲|制作人|监制|出品|录音|混音|母带|吉他|贝斯|键盘|和音|弦乐|企划|统筹|发行|OP|SP)\s*[:：]"""
    )

    fun parse(raw: String?): List<LyricLine> {
        if (raw.isNullOrBlank()) return emptyList()
        // 有的源把换行写成字面 \n，先还原
        val text0 = raw.replace("\\n", "\n")

        val result = mutableListOf<LyricLine>()
        val pending = mutableListOf<String>()
        var lastTime = 0L

        text0.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || META.matches(line)) return@forEach
            val times = TAG.findAll(line).mapNotNull { m ->
                val min = m.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val sec = m.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                val fracRaw = m.groupValues[3]
                val ms = if (fracRaw.isEmpty()) 0L else fracRaw.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                min * 60_000L + sec * 1000L + ms
            }.toList()
            val body = line.replace(TAG, "").trim()

            if (times.isEmpty()) {
                if (body.isNotEmpty()) pending += body
                return@forEach
            }
            if (body.isEmpty()) return@forEach

            // 把攒着的无标签行均分到「上一时间戳 → 这一时间戳」之间
            if (pending.isNotEmpty()) {
                val from = lastTime
                val to = times.first()
                val step = if (to > from) (to - from) / (pending.size + 1) else 0L
                pending.forEachIndexed { i, t ->
                    result += LyricLine(from + step * (i + 1), t)
                }
                pending.clear()
            }

            // 同一行里可能真的含换行（整段歌词塞一个时间标签），拆成多行
            val parts = body.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size > 1) {
                var t = times.first()
                parts.forEach { p ->
                    result += LyricLine(t, p)
                    t += 4_000L
                }
            } else {
                times.forEach { t -> result += LyricLine(t, parts.firstOrNull() ?: body) }
            }
            lastTime = maxOf(lastTime, times.last())
        }

        var tail = lastTime
        pending.forEach { p ->
            tail += 4_000L
            result += LyricLine(tail, p)
        }

        return result
            .filter { it.text.isNotBlank() && !CREDITS.containsMatchIn(it.text) }
            .distinctBy { it.timeMs to it.text }
            .sortedBy { it.timeMs }
    }

    /** 当前播放位置落在第几行（返回 -1 表示还没到第一行） */
    fun indexAt(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= positionMs) idx = i else break
        }
        return idx
    }
}
