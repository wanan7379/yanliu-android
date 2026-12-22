package com.yanchi.music.core.network

import android.content.Context
import android.content.SharedPreferences

/**
 * 网络节奏的三个阀，可在设置页现调、立即生效，不用重打包。
 *
 * 为什么做成可调：这些数是拿真机日志试出来的经验值，不是定理。
 * - 机房/模拟器网络好、站点没风控时，压着跑纯属自残（一轮 26 源搜索要排好几波）；
 * - 被站点风控时（B 站 412、荔枝 403、网易云 -462），又要能立刻收回来，而不是重出包。
 * 所以默认值给得比过去宽，出问题往回收也是用户在设置里滑一下。
 *
 * 只影响搜索/取流/歌词这些走 OkHttp 的请求；播放音频视频走 media3 的 HttpDataSource，
 * 不受这里约束。
 */
object GatePrefs {

    private const val PREFS = "yanting_gate_v1"

    const val KEY_CONCURRENCY = "concurrency"
    const val KEY_INTERVAL_MS = "interval_ms"
    const val KEY_SLOW_INTERVAL_MS = "slow_interval_ms"

    /** 全局同时在飞的上限。原 32 是「兜住极端堆积」的安全网，现在默认再往上开一档 */
    const val DEFAULT_CONCURRENCY = 48

    /** 同域名两次请求的最小间隔：80ms ≈ 12.5 次/秒（原 120ms ≈ 8 次/秒） */
    const val DEFAULT_INTERVAL_MS = 80

    /** 风控敏感站点（B 站 web 接口）的间隔：240ms（原 300ms） */
    const val DEFAULT_SLOW_INTERVAL_MS = 240

    // 可调范围：下限不放太低，避免一不小心把风控调到必炸；上限也没必要更宽
    const val MIN_CONCURRENCY = 16
    const val MAX_CONCURRENCY = 96
    const val MIN_INTERVAL_MS = 30
    const val MAX_INTERVAL_MS = 500
    const val MIN_SLOW_INTERVAL_MS = 60
    const val MAX_SLOW_INTERVAL_MS = 1_000

    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                }
            }
        }
        apply()
    }

    fun concurrency(): Int =
        (prefs?.getInt(KEY_CONCURRENCY, DEFAULT_CONCURRENCY) ?: DEFAULT_CONCURRENCY)
            .coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)

    fun intervalMs(): Int =
        (prefs?.getInt(KEY_INTERVAL_MS, DEFAULT_INTERVAL_MS) ?: DEFAULT_INTERVAL_MS)
            .coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    fun slowIntervalMs(): Int =
        (prefs?.getInt(KEY_SLOW_INTERVAL_MS, DEFAULT_SLOW_INTERVAL_MS) ?: DEFAULT_SLOW_INTERVAL_MS)
            .coerceIn(MIN_SLOW_INTERVAL_MS, MAX_SLOW_INTERVAL_MS)

    fun putConcurrency(v: Int) {
        val fixed = v.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
        prefs?.edit()?.putInt(KEY_CONCURRENCY, fixed)?.apply()
        apply()
    }

    fun putIntervalMs(v: Int) {
        val fixed = v.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
        prefs?.edit()?.putInt(KEY_INTERVAL_MS, fixed)?.apply()
        apply()
    }

    fun putSlowIntervalMs(v: Int) {
        val fixed = v.coerceIn(MIN_SLOW_INTERVAL_MS, MAX_SLOW_INTERVAL_MS)
        prefs?.edit()?.putInt(KEY_SLOW_INTERVAL_MS, fixed)?.apply()
        apply()
    }

    /** 把当前偏好推给两个闸；进程启动与每次改动都调一次 */
    fun apply() {
        GlobalGate.limit = concurrency()
        HostGate.baseIntervalMs = intervalMs().toLong()
        HostGate.slowIntervalMs = slowIntervalMs().toLong()
    }
}
