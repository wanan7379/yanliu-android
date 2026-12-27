package com.yanchi.music.core.log

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局未捕获异常兜底：写进 [YLog]（「我的 - 运行日志」能直接看）、落一份到 `files/crash-last.txt`，
 * 并在下一次启动时 Toast 提示「上次异常退出」。
 *
 * 两条刻意的选择：
 *  - **不吞异常**。记录完仍然交给系统默认处理器，进程照常结束 —— 吞掉只会让界面停在一个坏状态，
 *    比崩更难查。
 *  - **提示放在下次启动**。崩溃瞬间主线程可能已经弹不出东西了，靠 `post` 出去那条 Toast 经常看不到；
 *    落盘 + 启动时读才是可靠的提示路径。
 */
object CrashGuard {
    private const val FILE = "crash-last.txt"
    private var installed = false

    /** 装上兜底。必须在 Application.onCreate 里调，晚了就捞不到启动期的崩 */
    fun install(app: Application) {
        if (installed) return
        installed = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val st = e.stackTraceToString()
                YLog.e("crash", "未捕获异常 ${t.name} ${e.javaClass.name}: ${e.message}\n$st", e)
                runCatching {
                    File(app.filesDir, FILE).writeText(
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) +
                            "\n" + st,
                    )
                }
                // 尽力弹一条；弹不出来也没关系，还有启动提示
                Handler(Looper.getMainLooper()).post {
                    runCatching {
                        Toast.makeText(
                            app,
                            "砚流出错了：${e.javaClass.simpleName}（详情见「我的 - 运行日志」）",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** 启动时检查上一次是不是崩着退的；有就提示一次，然后把标记清掉（不反复打扰） */
    fun reportLastCrash(app: Application) {
        val f = File(app.filesDir, FILE)
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrNull()
        runCatching { f.delete() }
        // 第一行是时间，第二行起是栈；取异常那一行做提示
        val head = text?.lineSequence()?.drop(1)?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
            .orEmpty()
        YLog.w("crash", "上次是异常退出：${head.ifEmpty { "（没有栈，可能是进程被杀）" }}")
        if (head.isEmpty()) return
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching {
                Toast.makeText(app, "上次异常退出：${head.take(80)}", Toast.LENGTH_LONG).show()
            }
        }, 1500)
    }
}
