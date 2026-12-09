package com.yanchi.music.core.quark

import android.content.Context
import android.content.SharedPreferences
import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.runBlocking

/**
 * 夸克转存的「暂存区」管理：目录 fid 记忆、启动清空、转存编排。
 *
 * 用户要求：在网盘里单独建一个目录（默认「砚听音乐」），播一首往里存一首；
 * 每次启动 App 只要检测到夸克登录态，就先把这目录里的残留清掉，不让它越积越多。
 */
object QuarkStaging {

    private const val PREFS = "yanting_quark"
    private const val KEY_DIR_FID = "dir_fid"

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var dirFid: String? = null

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    prefs = p
                    dirFid = p.getString(KEY_DIR_FID, null)
                }
            }
        }
    }

    fun hasLogin(): Boolean = QuarkClient.cookie() != null

    private fun remember(fid: String) {
        dirFid = fid
        prefs?.edit()?.putString(KEY_DIR_FID, fid)?.apply()
    }

    /** 启动时清空上一次留下的文件；不阻塞主线程 */
    fun clearOnLaunch() {
        val cookie = QuarkClient.cookie()
        if (cookie.isNullOrBlank()) return
        Thread {
            runBlocking {
                runCatching {
                    val client = QuarkClient(cookie)
                    // 目录 fid 可能因用户手删而失效，查一次再删
                    val fid = client.ensureDir()
                    if (fid.isNullOrBlank()) {
                        YLog.w("quark", "启动清空：找不到目录")
                    } else {
                        remember(fid)
                        val n = client.clearDir(fid)
                        YLog.i("quark", "启动清空：目录已处理，删除 $n 个残留")
                    }
                }.onFailure { YLog.w("quark", "启动清空失败: ${it.message}") }
            }
        }.start()
    }

    /**
     * 转存一首：确保目录存在、清掉旧文件、转存新的，返回可播直链。
     * 每次只保留正在播的这一首，目录不会堆积。
     */
    suspend fun stage(shareUrl: String): QuarkClient.Staged? {
        val cookie = QuarkClient.cookie()
        if (cookie.isNullOrBlank()) {
            YLog.w("quark", "没登录夸克，无法转存")
            return null
        }
        val client = QuarkClient(cookie)
        val fid = dirFid?.takeIf { it.isNotBlank() } ?: client.ensureDir()
        if (fid.isNullOrBlank()) {
            YLog.w("quark", "拿不到转存目录")
            return null
        }
        remember(fid)
        // 先清旧文件：慢网盘上多留一首就容易顶到容量，也没必要
        client.clearDir(fid)
        return client.transfer(shareUrl, fid)
    }

    /** 直链播放要带的头（Cookie + UA + Referer） */
    fun playHeaders(): Map<String, String>? {
        val cookie = QuarkClient.cookie() ?: return null
        return QuarkClient(cookie).downloadHeaders().also {
            YLog.i("quark", "直链播放头已附上（${it.size} 项）")
        }
    }
}
