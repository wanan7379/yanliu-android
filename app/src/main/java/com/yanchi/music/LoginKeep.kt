package com.yanchi.music

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.yanchi.music.core.auth.LoginKeeper
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.runBlocking

/**
 * 登录态保活的后台部分：闹钟每 3 小时叫一次，[LoginKeepReceiver] 里跑一轮
 * [LoginKeeper.renewAll]。
 *
 * 为什么不用 WorkManager：这个工程是 `--offline` 出包的，`androidx.work` 不在
 * Gradle 缓存里，加依赖直接构建失败。`setInexactRepeating` 是平台 API，够用：
 * 3 小时的粒度上，系统为省电把这次唤醒推迟十几分钟没有任何影响。
 *
 * 已知边界（如实说明，不假装覆盖）：机器重启后闹钟会丢，要等下次打开 App 时
 * 在 [MusicApp.onCreate] 里重新排上；进程被杀不影响闹钟本身。
 */
object LoginKeepAlarm {

    private const val REQUEST = 7301
    private const val EVERY = 3 * 60 * 60 * 1000L
    private const val PREFS = "yanting_keep"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun pi(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx,
        REQUEST,
        Intent(ctx, LoginKeepReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * 排下一轮。**不能每次启动都无条件重排**：`setInexactRepeating` 会重置计时，
     * 而这个 App 一天要开好几次，无条件重排等于永远等不到 3 小时。
     * 所以记一个「已排到哪个时刻」，还没到就不动。
     */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        val at = p.getLong("at", 0L)
        if (at in (now + 60_000)..(now + EVERY + 60_000)) {
            YLog.i("keep", "保活闹钟已在排队（${(at - now) / 60_000} 分钟后）")
            return
        }
        val fireAt = now + EVERY
        runCatching {
            am.set(AlarmManager.RTC_WAKEUP, fireAt, pi(ctx))
            p.edit().putLong("at", fireAt).apply()
            YLog.i("keep", "登录态保活闹钟已排：3 小时后，此后每轮自己续排")
        }.onFailure { YLog.w("keep", "闹钟排不上：${it.javaClass.simpleName} ${it.message}") }
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(pi(ctx)) }
        prefs(ctx).edit().remove("at").apply()
    }

    /** 这一轮跑完了，把下一轮排上（Recevier 里调） */
    internal fun scheduleNext(ctx: Context) {
        prefs(ctx).edit().remove("at").apply()
        schedule(ctx)
    }
}

class LoginKeepReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 接收器只有几秒寿命，跑网络必须 goAsync 把 wake lock 续到 finish()
        val pending = goAsync()
        val app = context.applicationContext
        Thread({
            runCatching {
                val n = runBlocking { LoginKeeper.renewAll() }
                YLog.i("keep", "后台续期完成：$n 个源")
            }.onFailure { YLog.w("keep", "后台续期失败：${it.javaClass.simpleName} ${it.message}") }
            runCatching { LoginKeepAlarm.scheduleNext(app) }
            pending.finish()
        }, "login-keep").start()
    }
}
