package com.yanchi.music.core.auth

import android.webkit.CookieManager

/**
 * 把 [CookieStore] 里的登录态推给一个临时 WebView（直播网页兜底、登录页回填都用它）。
 *
 * 不能只按精确 host 写：斗鱼登录 Cookie 落在 `passport.douyu.com`，直播间在 `www.douyu.com`，
 * 按精确 host 写过去子域拿不到，网页里就是未登录态。所以按「可注册域」收齐整站 Cookie，
 * 并给非同名 host 的条目补 `Domain=.可注册域`，一次写进去。
 *
 * 纯逻辑（[baseDomain] / [sameSite] / [plan]）不碰 Android，单测直接跑。
 */
object WebCookieBridge {

    /** 一条待写入：写到哪个 url、写什么 */
    data class Push(val url: String, val cookie: String) {
        /** 日志用，别把 Cookie 值打出去——只打名字 */
        val name: String get() = cookie.substringBefore('=').trim()
        val domain: String get() = url.substringAfter("://").trimEnd('/')
    }

    /**
     * 可注册域（Cookie 的作用域上限）。只按「两段」切会把 `douyu.com.cn`、`bilibili.co.uk`
     * 这类切成 `com.cn` 而不匹配，因此常见二级后缀取三段。
     */
    fun baseDomain(host: String): String {
        val h = host.trim().lowercase().trimEnd('.')
        if (h.isBlank()) return ""
        // IPv4 / IPv6 / localhost：没有「域」的概念，原样返回
        if (h.contains(':') || h == "localhost" || h.all { it.isDigit() || it == '.' }) return h
        val parts = h.split('.').filter { it.isNotBlank() }
        if (parts.size <= 2) return parts.joinToString(".")
        val tail2 = parts.takeLast(2).joinToString(".")
        val twoLevel = tail2 in SECOND_LEVEL
        return parts.takeLast(if (twoLevel) 3 else 2).joinToString(".")
    }

    /**
     * 同一站点（同一可注册域）的所有 Cookie 记录。host 自己那条排最前，
     * 保证同名 Cookie 由「更贴近的域」覆盖——和浏览器的作用域优先级一致。
     */
    fun sameSite(entries: Map<String, String>, host: String): List<Pair<String, String>> {
        val h = host.trim().lowercase()
        val base = baseDomain(h)
        val out = ArrayList<Pair<String, String>>(entries.size)
        entries[h]?.let { out += h to it }
        for ((k, v) in entries) {
            val key = k.trim().lowercase()
            if (key == h || v.isBlank()) continue
            if (key == base || baseDomain(key) == base) out += key to v
        }
        return out
    }

    /**
     * 生成写入计划。
     *
     * - 记录 host 与目标 host **完全相同**：按精确 host 写，不加 `Domain`
     *   （加了反而会让某些站方校验的 host-only Cookie 失效）。
     * - 记录 host 是**同站子域**（如 `passport.douyu.com` → 目标 `www.douyu.com`）：
     *   带上 `Domain=.可注册域` 写到可注册域上，这样目标 host 与其它子域都收得到。
     * - 可注册域本身就等于记录 host（登录就发生在主域）：两条都写——精确那条 + 主域那条。
     */
    fun plan(entries: Map<String, String>, url: String): List<Push> {
        val host = hostOf(url).lowercase()
        if (host.isBlank()) return emptyList()
        val base = baseDomain(host)
        val out = LinkedHashMap<String, Push>()   // url+名字 去重，后者覆盖前者
        for ((recHost, raw) in sameSite(entries, host)) {
            for (kv in split(raw)) {
                val exact = recHost == host
                val u = if (exact) "https://$host/" else "https://$base/"
                val body = if (exact || base.isBlank()) kv else "$kv; Domain=.$base"
                out["$u|${kv.substringBefore('=').trim()}"] = Push(u, body)
            }
        }
        return out.values.toList()
    }

    /** Android 侧唯一做的事：照计划 `setCookie` + `flush`，返回写入条数 */
    fun push(cm: CookieManager, entries: Map<String, String>, url: String): List<Push> {
        val planned = plan(entries, url)
        if (planned.isEmpty()) return planned
        cm.setAcceptCookie(true)
        for (p in planned) runCatching { cm.setCookie(p.url, p.cookie) }
        runCatching { cm.flush() }
        return planned
    }

    /**
     * 退出登录：让 WebView 里同名的那批 Cookie 一起过期。
     * 只清 [CookieStore] 不够——WebView 有自己的 Cookie 库，条目还在，
     * 下次打开登录页站点照旧显示「已登录」，再点一次保存又把登录态写回来了。
     */
    fun expire(cm: CookieManager, host: String, names: List<String>): Int {
        if (names.isEmpty()) return 0
        // host 可能是 `www.douyin.com`，也可能是 `https://www.douyin.com`（LoginSpecs 里就是带协议的）。
        // 以前直接拿原串拼 URL，得到 `https://https://www.douyin.com/` 这种畸形地址，
        // setCookie 不报错也不生效 —— 真机日志里 21 个名字只动作了 21 次（应该是 42 次），
        // host-only 那份一条没删，罐里两份 sessionid 原样并存。
        val h = hostOf(host)
        val base = baseDomain(h)
        val urls = buildList {
            add("https://$h/")
            if (base.isNotBlank() && base != h) add("https://$base/")
        }
        var n = 0
        cm.setAcceptCookie(true)
        for (u in urls) {
            for (name in names) {
                if (runCatching { cm.setCookie(u, "$name=; Max-Age=0; Path=/") }.isSuccess) n++
                // 删除只作用于完全相同的 (domain, path) 组合：站点在 `.douyin.com` 与 host-only
                // 各存过一份同名 cookie 时，只删 host-only 那条，带 domain 的那条还在 ——
                // 抖音登录后 sessionid 出现「两条同名不同值」正是这么来的（getCookie 只返回一条，
                // 服务端拿到的却是另一条）。所以带 domain 的也要各删一次。
                if (base.isNotBlank() && base != h) {
                    if (runCatching { cm.setCookie(u, "$name=; Max-Age=0; Path=/; Domain=.$base") }.isSuccess) n++
                }
            }
        }
        runCatching { cm.flush() }
        return n
    }

    /**
     * 是不是一个「干净」的抖音会话 id：32 位十六进制。
     *
     * 罐里同名 cookie 有多份时 `CookieManager.getCookie` 会把它们挤在同一段里返回，
     * 长度能到 91 位（真机 06:04 / 06:08 日志都是 `sessionid=有 fb62f3…91位`）。
     * 以前只判 `length > 20`，等于把拼接串当真值写进库、又写回罐。
     */
    fun isSid(v: String): Boolean {
        // 站点的 sessionid 有两种写法：纯 32 位十六进制，以及 `id%7C过期%7C签发%7C日期`
        // （0.18.25 能登录的那份导出就是后一种，93 字符）。取 `%7C` / `|` 之前那段判。
        val core = v.substringBefore("%7C").substringBefore('|').trim()
        return core.length == 32 && core.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
    }

    /** `name=value; name2=value2` 切成单条；属性段（Path/Domain/Expires…）不往 CookieStore 里写 */
    internal fun split(raw: String): List<String> =
        raw.split(';')
            .map { it.trim() }
            .filter { kv ->
                val name = kv.substringBefore('=').trim()
                name.isNotBlank() && kv.contains('=') &&
                    name.lowercase() !in ATTR
            }

    /** url 的 host；不给协议时也认（`www.douyu.com/123`） */
    internal fun hostOf(url: String): String =
        url.trim().substringAfter("://", url.trim())
            .substringBefore('/').substringBefore('?').substringBefore('#')
            .substringBefore(':').trim().lowercase()

    private val ATTR = setOf("path", "domain", "expires", "max-age", "secure", "httponly", "samesite")

    /** 常见的「二级公有后缀」：只有这些出现在末尾两段时才算三级可注册域 */
    private val SECOND_LEVEL = setOf(
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn",
        "com.hk", "com.tw", "com.sg", "com.au", "com.br", "com.mx",
        "co.uk", "org.uk", "co.jp", "co.kr", "co.in", "co.nz",
    )
}
