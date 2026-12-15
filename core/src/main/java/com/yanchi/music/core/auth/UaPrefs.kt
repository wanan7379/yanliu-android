package com.yanchi.music.core.auth

import android.content.Context
import android.content.SharedPreferences

/**
 * 记住每个源上次在登录页用的是哪种 UA。
 *
 * 站点行为会变：今天桌面 UA 能给登录表单，明天可能只有移动 UA 才出二维码。
 * 所以 UA 在登录页上是可现场切换的，但切换结果要记住——下次进同一个源的登录页
 * 直接沿用上次的选择，不用每次重新试。
 *
 * 只存 `desktop` / `mobile` 两个值，没存过就退回 [LoginSpec.desktopUa] 的默认。
 */
object UaPrefs {

    // v2：咪咕从移动站改回 PC 版后，v1 里记的「mobile」是旧结论，不能再沿用
    private const val PREFS = "yanting_login_ua_v2"
    const val DESKTOP = "desktop"
    const val MOBILE = "mobile"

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

    /** 上次这个源用的 UA；没有记录时返回 null，交给调用方用 spec 默认值 */
    fun get(sourceId: String): String? = prefs?.getString(sourceId, null)

    fun put(sourceId: String, ua: String) {
        prefs?.edit()?.putString(sourceId, ua)?.apply()
    }

    /** 便捷：直接判是不是桌面 UA；没记录就跟随 spec 默认 */
    fun isDesktop(sourceId: String, default: Boolean): Boolean =
        when (get(sourceId)) {
            DESKTOP -> true
            MOBILE -> false
            else -> default
        }
}
