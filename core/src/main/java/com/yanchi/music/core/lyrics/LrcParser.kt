package com.yanchi.music.core.lyrics

/**
 * 一行歌词。timeMs 为这一行开始的时间点。
 *
 * [translation] 是这一行的译文（网易云的 `tlyric`、汽水的翻译行都会给）——
 * 两个产品都是**原文主行 + 译文次行、同屏上下两行**，不是拼成一行：
 * 拼一行在中英混排里会把句子撑爆换行，而且逐字染色没法只染原文。所以译文挂在这一行上，
 * 由界面画在下面一行小字，不参与逐字进度。
 */
data class LyricLine(val timeMs: Long, val text: String, val translation: String? = null)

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
    /**
     * 时间标签。**尾部允许 `-N` / `+N` 后缀**：网易云有一批歌词写成 `[00:00.00-1]`，
     * 那是逐字轨的人声编号（`-1` = 主唱），不是时间的一部分。
     * 老正则要求 `]` 紧跟毫秒，于是整首歌词**一行都认不出来**，全被当成「无标签行」，
     * 界面上就是原样显示 `[00:00.00-1] 作词 : …`（真机 2026-12-27 截图）。
     */
    private val TAG = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?(?:[-+]\d+)?]""")
    private val META = Regex("""^\[[a-zA-Z]{2,}:.*]""")

    /**
     * 行内逐字角标 `<00:12.34>`（QQ 音乐 qrc 转 lrc、部分 KTV 版 LRC 会带）。
     * 不剥掉就会连标签一起画在歌词行里，和 [TAG] 漏认是同一类症状。
     */
    private val ANGLE_TAG = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    /** 歌词里夹带的制作人员行，汽水那种歌词页不显示，这里一并剔除 */
    private val CREDITS = Regex(
        """^\s*(作词|作曲|编曲|制作人|监制|出品|录音|混音|母带|吉他|贝斯|键盘|和音|弦乐|企划|统筹|发行|OP|SP)\s*[:：]"""
    )

    /**
     * 主歌词 + 译文歌词各解析一份，按时间戳合并。
     *
     * 两份 LRC 的时间戳通常逐字相同，但跨源拼来的会差十几毫秒，所以给 [ALIGN_TOLERANCE_MS] 容差；
     * 超出的译文**不硬塞**（宁可不显示，也不要把上一句翻到这一行上）。
     */
    fun parse(raw: String?, translation: String?): List<LyricLine> {
        val main = parseOne(raw)
        if (main.isEmpty() || translation.isNullOrBlank()) return main
        val trans = parseOne(translation)
        if (trans.isEmpty()) return main
        return align(main, trans)
    }

    /** 对齐容差：两份 LRC 同一句最多差这么多毫秒 */
    private const val ALIGN_TOLERANCE_MS = 400L

    private fun align(main: List<LyricLine>, trans: List<LyricLine>): List<LyricLine> {
        val out = ArrayList<LyricLine>(main.size)
        var j = 0
        for (line in main) {
            // 双指针：trans 也按时间升序，只往前走，不会回头找（长歌词也不会变慢）
            while (j + 1 < trans.size &&
                kotlin.math.abs(trans[j + 1].timeMs - line.timeMs) <= kotlin.math.abs(trans[j].timeMs - line.timeMs)
            ) j++
            val near = trans.getOrNull(j)
            val tr = near?.text?.takeIf {
                it.isNotBlank() && kotlin.math.abs(near.timeMs - line.timeMs) <= ALIGN_TOLERANCE_MS &&
                    // 译文和原文完全一样就当没有（有的站把原文抄一份进 tlyric）
                    it.trim() != line.text.trim()
            }
            out += if (tr != null) line.copy(translation = tr) else line
        }
        return out
    }

    fun parse(raw: String?): List<LyricLine> = parseOne(raw)

    private fun parseOne(raw: String?): List<LyricLine> {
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
            val body = line.replace(TAG, "").replace(ANGLE_TAG, "").trim()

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
