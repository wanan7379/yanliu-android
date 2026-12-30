package com.yanchi.music.core.auth

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import java.util.concurrent.ConcurrentHashMap

/**
 * 「这个账号现在还能不能用」——联网问站点，而不是看本地有没有 Cookie。
 *
 * 起因是真实的坑：B 站的 SESSDATA 时间戳写着 2027 年才过期，服务端却回 `-101 账号未登录`；
 * 抖音的 `sid_guard` 早就过期半个月。旧实现 [AuthHeaders.loggedIn] 只判断
 * 「本地 Cookie 非空」，于是内容源页给这两个源都打了绿点「已登录」，用户搜不出东西，
 * 回头只能怀疑是 App 坏了。
 *
 * 现在的口径：
 *  - [State.LOGGED_IN]  服务端明确认了（探针通过），才允许说「已登录」
 *  - [State.EXPIRED]    本地有凭据，服务端不认了 —— 必须直说「登录已过期，点这里重登」
 *  - [State.ABSENT]     本地压根没有登录态
 *  - [State.UNKNOWN]    有凭据，但这站没有免签名的「当前用户」接口，**不猜**，只说「未核验」
 *
 * 只用 [Http.client] 发请求：走同一套节流阀与 Cookie 注入，不会因为一个体检把站点惹毛；
 * 结果缓存 10 分钟，进页面刷一次就够，不反复打。
 */
object AuthProbe {

    enum class State {
        LOGGED_IN,
        EXPIRED,
        ABSENT,
        UNKNOWN,
    }

    /**
     * @param state 判定结果
     * @param detail 一句话给用户看，别写「code=-101」这种只有开发者看得懂的东西
     * @param at 判定时刻
     */
    data class Result(val state: State, val detail: String, val at: Long)

    private const val LOG = "authprobe"
    private const val TTL_MS = 10 * 60 * 1000L

    private val cache = ConcurrentHashMap<String, Result>()

    /** 最近一次体检结果；没验过返回 null（UI 据此显示「未核验」而不是「已登录」） */
    fun cached(sourceId: String): Result? {
        val r = cache[sourceId] ?: return null
        return if (System.currentTimeMillis() - r.at < TTL_MS) r else null
    }

    /** 登录/登出/导入之后调用，下一次必然重新问站点 */
    fun invalidate(sourceId: String) {
        cache.remove(sourceId)
    }

    fun invalidateAll() {
        cache.clear()
    }

    /**
     * 本地有没有「该带的凭据」。这是事实判断，不是有效性判断：
     * 有凭据 ≠ 还能用，能不能用得由 [check] 问服务端。
     */
    fun hasCredentials(spec: LoginSpec): Boolean {
        if (spec.requiredKeys.isEmpty()) {
            return !CookieStore.cookieFor(spec.cookieHost).isNullOrBlank() ||
                TokenStore.entriesOf(spec.sourceId).isNotEmpty()
        }
        if (spec.requiredKeys.any { CookieStore.hasKey(spec.cookieHost, it) }) return true
        return TokenStore.entriesOf(spec.sourceId).keys.any { entry ->
            val name = entry.substringAfterLast('#')
            spec.requiredKeys.any { name.equals(it, ignoreCase = true) || name.startsWith(it + "=") }
        }
    }

    /** 这个源有没有「不用签名就能问」的验真接口——保活时据此选走探针还是走首页接触 */
    fun canVerify(spec: LoginSpec): Boolean = probeOf(spec) != null

    /** 退出登录时把这一源的体检结论一起作废，否则退回内容源页还挂着旧结论 */
    fun forget(sourceId: String) {
        cache.remove(sourceId)
    }

    /** 不联网的即时判断：没凭据就没凭据，其余等 [check] */
    fun quickState(spec: LoginSpec): State = when {
        !hasCredentials(spec) -> State.ABSENT
        probeOf(spec) == null -> State.UNKNOWN
        else -> cached(spec.sourceId)?.state ?: State.UNKNOWN
    }

    /**
     * 问一次站点。`force=false` 且缓存还新鲜时直接返回缓存。
     *
     * 网络不通**不算过期**：那是「不知道」。把网络问题说成登录失效，比不说更坏。
     */
    suspend fun check(spec: LoginSpec, force: Boolean = false): Result {
        if (!force) cached(spec.sourceId)?.let { return it }

        if (!hasCredentials(spec)) {
            return Result(State.ABSENT, "未登录", System.currentTimeMillis()).also {
                cache[spec.sourceId] = it
            }
        }

        // 抖音没有免签名的「当前用户」接口（要 a_bogus 现签），但 `sid_guard` 是站点自己下发的
        // 会话有效期，形如 `hash|过期秒|下发秒|…`。按它判，不猜别的。
        if (spec.sourceId == LoginSpecs.DOUYIN_ID) {
            return douyinLocal().also { cache[spec.sourceId] = it }
        }

        val probe = probeOf(spec)
            ?: return Result(State.UNKNOWN, "凭据已保存 · 站点没有可直连的验真接口", System.currentTimeMillis())
                .also { cache[spec.sourceId] = it }
        val url = probe.url().orEmpty()
        if (url.isBlank()) {
            return Result(State.UNKNOWN, "缺判定所需的标识（如 uin），未核验", System.currentTimeMillis())
                .also { cache[spec.sourceId] = it }
        }

        val body = runCatching {
            Http.call(url, probe.headers) { resp ->
                if (resp.code >= 400) "" else resp.body.string()
            }
        }.getOrElse { e ->
            // 页面销毁会取消探针协程，那不是「体检失败」，也不能把 UNKNOWN 写进缓存。
            // 取消必须原样往上抛：吞掉它等于让 withContext 里的后续代码继续跑在被销毁的页面上。
            if (e is kotlinx.coroutines.CancellationException) throw e
            YLog.w(LOG, "${spec.sourceId} 体检失败：${e.message}")
            return Result(State.UNKNOWN, "核验失败：网络不通", System.currentTimeMillis())
                .also { cache[spec.sourceId] = it }
        }

        val result = probe.judge(body)
        YLog.i(LOG, "${spec.sourceId} -> ${result.state} ${result.detail}")
        cache[spec.sourceId] = result
        return result
    }

    // ── 各站的「当前用户」探针 ─────────────────────────────────────────
    //
    // 只收**不需要签名**、能直接用登录 Cookie 打的接口。要 a_bogus / reqid+Secret / appid
    // 才能调的（酷我、千千、酷狗、咪咕、蜻蜓）一律不给探针——与其瞎试路径得出一个
    // 假结论，不如老实显示 UNKNOWN。

    private class Probe(
        val url: () -> String?,
        val headers: Map<String, String> = emptyMap(),
        val judge: (String) -> Result,
    )

    private fun ok(detail: String) = Result(State.LOGGED_IN, detail, System.currentTimeMillis())
    private fun expired(detail: String) = Result(State.EXPIRED, detail, System.currentTimeMillis())

    private fun json(body: String): org.json.JSONObject? =
        runCatching { org.json.JSONObject(body) }.getOrNull()

    private fun probeOf(spec: LoginSpec): Probe? = when (spec.sourceId) {
        // 夸克：account/info 只要登录态，回 nickname。未登录是 401 require login [guest]
        "quark" -> Probe(
            url = { "https://pan.quark.cn/account/info?fr=pc&platform=pc" },
            headers = mapOf("Referer" to "https://pan.quark.cn/", "Origin" to "https://pan.quark.cn"),
        ) { body ->
            val o = json(body)
            val nick = o?.optJSONObject("data")?.optString("nickname").orEmpty()
            when {
                nick.isNotBlank() -> ok("已登录 · $nick")
                o?.optBoolean("success") == false -> expired("登录已过期（账号接口不认这份 Cookie）")
                else -> expired("登录已过期（账号接口没给昵称）")
            }
        }

        // 网易云：MUSIC_U 有效时 account.id 才有值
        "netease" -> Probe(
            url = { "https://music.163.com/api/nuser/account/get" },
            headers = mapOf("Referer" to "https://music.163.com/"),
        ) { body ->
            val o = json(body)
            val acc = o?.optJSONObject("account")
            val id = acc?.optLong("id") ?: 0L
            val nick = o?.optJSONObject("profile")?.optString("nickname").orEmpty()
            if (id > 0) ok(if (nick.isBlank()) "已登录" else "已登录 · $nick")
            else expired("登录已过期（MUSIC_U 不被认）")
        }

        // B站：nav 的 data.isLogin 是官方口径，`-101` 就是未登录
        "bilibili" -> Probe(
            url = { "https://api.bilibili.com/x/web-interface/nav" },
            headers = mapOf("Referer" to "https://www.bilibili.com/"),
        ) { body ->
            val o = json(body)
            val data = o?.optJSONObject("data")
            val logged = data?.optBoolean("isLogin") == true && (o?.optInt("code") ?: -1) == 0
            val name = data?.optString("uname").orEmpty()
            if (logged && name.isNotBlank()) ok("已登录 · $name")
            else expired("登录已过期（B站回账号未登录，SESSDATA 已被作废）")
        }

        // 懒人听书：这站自己就有 getUserInfo，回 nickname 才算真登录
        "lrts" -> Probe(
            url = { "https://m.lrts.me/ajax/getUserInfo" },
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36",
                "Referer" to "https://m.lrts.me/",
            ),
        ) { body ->
            val nick = json(body)?.optString("nickname").orEmpty()
            if (nick.isNotBlank()) ok("已登录 · $nick")
            else expired("登录已过期（getUserInfo 没给昵称，搜索会回 485）")
        }

        // 喜马拉雅：ret=200 且 data.uid 有值
        "ximalaya" -> Probe(
            url = { "https://www.ximalaya.com/revision/main/getCurrentUser" },
            headers = mapOf("Referer" to "https://www.ximalaya.com/"),
        ) { body ->
            val o = json(body)
            val uid = o?.optJSONObject("data")?.optLong("uid") ?: 0L
            val nick = o?.optJSONObject("data")?.optString("nickname").orEmpty()
            if ((o?.optInt("ret") ?: -1) == 200 && uid > 0) {
                ok(if (nick.isBlank()) "已登录" else "已登录 · $nick")
            } else expired("登录已过期（ret=${o?.optInt("ret")}）")
        }

        // QQ音乐：没有「我是谁」的免签接口，用「这个 uin 的歌单能不能取」来判断
        "qq" -> Probe(
            url = {
                val uin = AuthHeaders.value("y.qq.com", "uin")
                    ?.trimStart('o', 'O', '0')
                if (uin.isNullOrBlank()) null
                else "https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss?hostuin=$uin&format=json&inCharset=utf8&outCharset=utf-8"
            },
            headers = mapOf("Referer" to "https://y.qq.com/"),
        ) { body ->
            val o = json(body)
            if ((o?.optInt("code") ?: -1) == 0) {
                val name = o?.optJSONObject("data")?.optString("hostname").orEmpty()
                ok(if (name.isBlank()) "已登录 · uin 有效" else "已登录 · $name")
            } else expired("登录已过期（uin 查不到用户）")
        }

        // 歌曲宝 / 放屁网：Laravel 站点，登录后 /member 才会出现「退出」
        "gequbao" -> memberPage("https://www.gequbao.com/member", "https://www.gequbao.com/")
        "fangpi" -> memberPage("https://www.fangpiw.com/member", "https://www.fangpiw.com/")

        else -> null
    }

    private fun memberPage(url: String, referer: String) = Probe(
        url = { url },
        headers = mapOf("Referer" to referer),
    ) { body ->
        if (body.contains("退出")) ok("已登录（会员页认这份 Cookie）")
        else expired("登录已过期（会员页没认出登录态）")
    }

    /** 抖音：按自己 cookie 里的 `sid_guard` 判，不联网也不猜 */
    private fun douyinLocal(): Result {
        val guard = AuthHeaders.value("www.douyin.com", "sid_guard").orEmpty()
        val exp = guard.split('|').getOrNull(1)?.toLongOrNull()
        val now = System.currentTimeMillis() / 1000
        return when {
            // 抖音的会话只有 6 小时，按「天」说会全说成「刚刚」。这里精确到小时。
            exp == null -> Result(State.UNKNOWN, "sid_guard 读不出来，判不了到期", System.currentTimeMillis())
            exp < now -> expired("登录已过期（到期 ${daysAgo(exp, now)}）")
            else -> ok("已登录 · 会话有效至 ${daysLeft(exp, now)}")
        }
    }

    private fun daysAgo(exp: Long, now: Long): String {
        val d = (now - exp) / 86400
        if (d > 0) return "$d 天前"
        val h = (now - exp) / 3600
        return if (h > 0) "$h 小时前" else "刚刚"
    }

    private fun daysLeft(exp: Long, now: Long): String {
        val d = (exp - now) / 86400
        if (d > 0) return "$d 天"
        val h = (exp - now) / 3600
        return if (h > 0) "$h 小时" else "不到一小时"
    }
}
