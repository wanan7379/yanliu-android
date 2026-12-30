package com.yanchi.music.core.auth

import android.content.Context
import android.content.SharedPreferences

/**
 * 登录页要不要「把 navigator 对齐成 Windows 桌面」。
 *
 * 为什么单独一个开关，而且**默认关**：
 *
 * 抖音桌面站用桌面 UA 才给登录面板，而 WebView 自报的 `navigator.platform` 是
 * 「Linux aarch64」、`screen` 是 361×801、`dpr` 3.5 —— 一条请求里两套身份，
 * 发请求容易被 403，所以 0.24.10 加了"指纹对齐"（`DesktopFingerprint`）。
 *
 * 但 `aa7fbae` 之前那套注入**实际没生效**（getter 打在 navigator 实例上，读出来还是原值），
 * 也就是说"以前能登录"的那几版，登录页身份是「桌面 UA + 真实的安卓 navigator」——
 * 自相矛盾，但每一项都是真的。`aa7fbae` 修好之后，`platform/uaData/dpr/touch`
 * 全被改成 Windows：身份自洽了，**整套却是伪造的**，底层 TLS/JS 引擎仍是 Android WebView。
 *
 * 抖音风控（`rmc-nocaptcha`）核的正是这套值，伪造组合反而是它模型里最可疑的特征。
 * 实测表现：QR 走完、服务端只发游客会话（`webcast/user/me` 20003、`profile/self` 8）。
 *
 * 所以这里不做默认值判断，做成现场可切的开关：关着登一次、开着登一次，两次日志一对比
 * 就知道该走哪条。选择按源记住，下次进登录页沿用。
 */
object FpPrefs {

    private const val PREFS = "yanting_login_fp"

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
    }

    /** 没记过就 false：默认用真实设备身份，不伪造 */
    fun isAligned(sourceId: String): Boolean = prefs?.getBoolean(sourceId, false) ?: false

    fun put(sourceId: String, aligned: Boolean) {
        prefs?.edit()?.putBoolean(sourceId, aligned)?.apply()
    }
}
