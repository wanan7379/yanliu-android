package com.yanchi.music.core.log

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** 一条日志：时间、级别、模块、正文 */
data class LogEntry(
    val time: String,
    val level: Char,
    val module: String,
    val message: String,
)

/**
 * 统一日志：tag 固定 YanTing，info / warn / error 三级。
 * 除了写 logcat，还留一份在内存环形缓冲里（最近 5000 条），真机上复现一次毛病要看完整链路，
 * 500 条连一次进页 + 搜一次 + 播一条都不够（用户 12-13 真机日志就是被截断的）
 * 「我的 - 运行日志」页直接读，真机上不用连 adb 也能看请求失败在哪。
 */
object YLog {
    const val TAG = "YanTing"
    private const val CAPACITY = 5000

    /** 关掉只影响输出，不影响内存缓冲（用户查问题时需要历史） */
    @Volatile
    var logcatEnabled: Boolean = true

    private val buffer = CopyOnWriteArrayList<LogEntry>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun entries(): List<LogEntry> = buffer.toList()

    /** 导出全部日志成一段文本，供「复制」按钮拷出去发人 */
    fun dump(): String = buildString {
        append("砚听运行日志 ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        append("\n")
        // 复制出去的也是时间倒序，和页面看到的一致（最新的在最上面）
        buffer.asReversed().forEach { append(it.time).append(' ').append(it.level).append(' ').append('[').append(it.module).append("] ").append(it.message).append('\n') }
    }

    fun clear() = buffer.clear()

    fun i(module: String, message: String) = write('I', module, message, null)

    fun w(module: String, message: String, tr: Throwable? = null) = write('W', module, message, tr)

    fun e(module: String, message: String, tr: Throwable? = null) = write('E', module, message, tr)

    private fun write(level: Char, module: String, message: String, tr: Throwable?) {
        val text = if (tr == null) message else "$message | ${tr.javaClass.simpleName}: ${tr.message}"
        val line = "[$module] $text"
        if (logcatEnabled) {
            when (level) {
                'E' -> if (tr != null) Log.e(TAG, line, tr) else Log.e(TAG, line)
                'W' -> if (tr != null) Log.w(TAG, line, tr) else Log.w(TAG, line)
                else -> Log.i(TAG, line)
            }
        }
        buffer.add(LogEntry(fmt.format(Date()), level, module, text))
        while (buffer.size > CAPACITY) buffer.removeAt(0)
    }
}
