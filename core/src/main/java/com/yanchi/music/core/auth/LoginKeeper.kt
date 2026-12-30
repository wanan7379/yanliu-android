package com.yanchi.music.core.auth

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http

/**
 * 登录态保活：每 3 小时把所有已保存的登录态「打一遍」。
 *
 * 站点给登录态续期的机制只有一种——**在有效期内收到带这份会话的请求，就在响应里下发新的
 * Cookie**（抖音 `sid_guard` 6 小时、B站 SESSDATA 到期前会刷）。所以保活不需要任何逆向：
 * 定期发一次该源最轻的真请求，`Http` 的 CookieInjector 会把响应里的 `Set-Cookie` 合并回
 * [CookieStore]。续上就续上，续不上日志里也看得见（「没下发」），不猜。
 *
 * 两种源分开走：
 *  - 有免签探针的（B站 nav、网易云 account、喜马 getCurrentUser…）：直接问账户接口，
 *    这一问既续期又顺手更新「已登录/已过期」结论；
 *  - 没有探针的（抖音/虎牙/斗鱼/千千/汽水）：用保存的 Cookie 打一次首页。抖音首页照样会
 *    下发 `ttwid` 这类域 Cookie，`sid_guard` 会不会一起刷由站点决定，日志如实记录。
 */
object LoginKeeper {

    private const val LOG = "keep"

    /** 一轮 = 一遍全部源；返回真正拿到响应的源数（用来判断这一轮有没有白跑） */
    suspend fun renewAll(): Int {
        var reached = 0
        for (spec in LoginSpecs.all) {
            if (!AuthProbe.hasCredentials(spec)) continue
            val r = runCatching {
                if (AuthProbe.canVerify(spec)) {
                    val res = AuthProbe.check(spec, force = true)
                    YLog.i(LOG, "${spec.sourceId} 续期+体检 -> ${res.state} ${res.detail}")
                    true
                } else {
                    touch(spec)
                }
            }.getOrElse { e ->
                // 网络不通不算失败，也不能因此把登录态改判成过期：下一轮再来
                YLog.w(LOG, "${spec.sourceId} 续期跳过：${e.javaClass.simpleName} ${e.message}")
                false
            }
            if (r) reached++
        }
        YLog.i(LOG, "本轮续期结束：$reached 个源有响应")
        return reached
    }

    /** 没探针的源：用保存的 Cookie 打一次首页，等站点自己下发 Set-Cookie */
    private suspend fun touch(spec: LoginSpec): Boolean {
        val url = "https://${spec.cookieHost}/"
        return Http.call(
            url,
            headers = mapOf("Referer" to "https://${spec.cookieHost}/"),
        ) { resp ->
            YLog.i(LOG, "${spec.sourceId} 首页接触 -> ${resp.code}（续期靠站点自己的 Set-Cookie）")
            resp.code in 200..399
        }
    }
}
