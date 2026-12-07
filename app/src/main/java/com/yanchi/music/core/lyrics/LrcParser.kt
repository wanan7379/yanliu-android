package com.yanchi.music.core.lyrics

/** 一行歌词。timeMs 为这一行开始的时间点 */
data class LyricLine(val timeMs: Long, val text: String)

/**
 * LRC 解析。兼容 [mm:ss]、[mm:ss.x]、[mm:ss.xx]、[mm:ss.xxx]，
 * 一行多个时间标签（重复句）会展开成多条；元信息行（[ti:] 等）与空行丢弃。
 */
object LrcParser {
    private val TAG = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

    fun parse(raw: String?): List<LyricLine> {
        if (raw.isNullOrBlank()) return emptyList()
        val result = mutableListOf<LyricLine>()
        raw.lineSequence().forEach { line ->
            val times = TAG.findAll(line).map { m ->
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = m.groupValues[3]
                val ms = if (fracRaw.isEmpty()) 0L else fracRaw.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                min * 60_000L + sec * 1000L + ms
            }.toList()
            val text = line.replace(TAG, "").trim()
            if (times.isEmpty() || text.isEmpty()) return@forEach
            times.forEach { result += LyricLine(timeMs = it, text = text) }
        }
        return result.sortedBy { it.timeMs }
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
