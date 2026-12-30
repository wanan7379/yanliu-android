package com.yanchi.music.core.auth

import android.content.Context
import com.yanchi.music.core.log.YLog
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 登录态的导入 / 导出。
 *
 * 为什么需要：登录态只存在这台手机上，换个设备、重装、或者要让别人帮着测，
 * 就得重新扫码一遍。导出一份 JSON 就能把「域名 Cookie + 各源 token」整包带走，
 * 导入回来直接生效——不碰密码，里面本来也只有 Cookie。
 *
 * 三种格式都认：
 *  1) 本 App 导出的 JSON
 *  2) 老版「复制全部登录态」的文本：`# music.163.com` 单独一行，下面一行是 Cookie 原文
 *  3) 只贴了一段 Cookie 原文时，按调用方给的域名落库（登录页里那个粘贴框走这条）
 */
object AuthPort {

    private const val VERSION = 1

    data class Result(
        val ok: Boolean,
        val hosts: Int = 0,
        val cookies: Int = 0,
        val tokens: Int = 0,
        val message: String = "",
    )

    /** 导出成 JSON 串：Cookie 按域名，token 按「源#类型#名字」 */
    fun exportJson(): String {
        val root = JSONObject()
        root.put("version", VERSION)
        root.put("app", "砚流")
        root.put(
            "exportedAt",
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()),
        )
        val cookies = JSONObject()
        CookieStore.allEntries().forEach { (host, raw) -> if (raw.isNotBlank()) cookies.put(host, raw) }
        root.put("cookies", cookies)
        val tokens = JSONObject()
        TokenStore.allEntries().forEach { (k, v) -> if (v.isNotBlank()) tokens.put(k, v) }
        root.put("tokens", tokens)
        return root.toString(2)
    }

    /**
     * 导出体积明细：整包几 MB 时，一眼看出是哪个域名 / 哪条 token 撑大的。
     *
     * 真机上导出过一份 2.58 MB 的登录态，压完还有 51 万字符，剪贴板照样放不下。
     * 抖音 83 个键的 Cookie 原文只有 8 K 左右，多出来的量必然是别的域写了巨型串
     * （整页 HTML、或者把某个 storage 大对象塞进了 cookie）。没有这份明细，
     * 只能靠猜是哪一家。
     */
    fun sizeReport(top: Int = 6): String {
        val rows = mutableListOf<Pair<String, Int>>()
        CookieStore.allEntries().forEach { (host, raw) -> if (raw.isNotBlank()) rows += "ck:$host" to raw.length }
        TokenStore.allEntries().forEach { (k, v) -> if (v.length > 200) rows += "tk:$k" to v.length }
        if (rows.isEmpty()) return "登录态为空"
        val total = rows.sumOf { it.second }
        val head = rows.sortedByDescending { it.second }.take(top)
            .joinToString("、") { "${it.first}=${it.second / 1024}K" }
        return "共 ${rows.size} 项 ${total / 1024}K，最大 $head"
    }

    /** 导出到应用私有目录，方便 adb pull 或直接分享出去 */    fun exportFile(context: Context): File {
        val dir = File(context.filesDir, "auth")
        if (!dir.exists()) dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA).format(Date())
        val file = File(dir, "yanting-auth-$stamp.json")
        file.writeText(exportJson())
        YLog.i("authport", "登录态导出 ${file.absolutePath} ${file.length()}B")
        return file
    }

    /** 导入。返回导入了多少，解析不了就明确说解析不了，不做部分猜测 */
    fun importText(text: String, fallbackHost: String? = null): Result {
        var body = text.trim()
        if (body.isEmpty()) return Result(false, message = "内容是空的")

        // 0) 压缩串（导出/复制时放不下剪贴板，[AuthPacker] 压了一层）：先还原再照常解析
        if (AuthPacker.isPacked(body)) {
            val plain = AuthPacker.unpack(body)
                ?: return Result(false, message = "这段是压缩过的登录态，但解不开（可能复制时被截断了）")
            YLog.i("authport", "登录态解压：${body.length} -> ${plain.length} 字符")
            body = plain.trim()
        }

        // 1) JSON
        if (body.startsWith("{")) {
            return runCatching {
                val root = JSONObject(body)
                var hosts = 0
                var cookies = 0
                var tokens = 0
                root.optJSONObject("cookies")?.let { obj ->
                    obj.keys().forEach { host ->
                        val raw = obj.optString(host, "").trim()
                        if (raw.isNotBlank()) {
                            // 导入的域名前缀 v= 防呆：直接从 # host 文本来的也一样
                            CookieStore.put(host.removePrefix("v="), raw)
                            hosts++
                            cookies++
                        }
                    }
                }
                root.optJSONObject("tokens")?.let { obj ->
                    obj.keys().forEach { k ->
                        val v = obj.optString(k, "").trim()
                        if (v.isNotBlank() && TokenStore.putByKey(k, v)) tokens++
                    }
                }
                Result(true, hosts, cookies, tokens, "导入了 $hosts 个域名的 Cookie、$tokens 条 token")
            }.getOrElse {
                // 是 JSON 但解析不了，再往下试文本格式
                parseHostBlocks(body, fallbackHost) ?: Result(false, message = "JSON 解析失败：${it.message}")
            }
        }

        // 2) 老格式 / 3) 一段裸 Cookie
        return parseHostBlocks(body, fallbackHost)
            ?: Result(false, message = "认不出这份内容：需要 App 导出的 JSON，或「# 域名 + Cookie 原文」的格式")
    }

    /**
     * 按 `# host` 分块解析；没见到 `# host` 就整段落给 [fallbackHost]。
     * 返回 null 表示这段文本里根本找不到能用的 Cookie。
     */
    private fun parseHostBlocks(body: String, fallbackHost: String?): Result? {
        var hosts = 0
        var cookies = 0
        val lines = body.split('\n')
        var pendingHost: String? = null
        val collected = LinkedHashMap<String, String>()

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                pendingHost = line.removePrefix("#").trim().substringBefore(' ')
            } else if (line.contains('=') && (pendingHost != null || fallbackHost != null)) {
                collected[pendingHost ?: fallbackHost!!] = line
                pendingHost = null
            }
        }

        // 整段就是一串 Cookie，没有 # 头
        if (collected.isEmpty() && fallbackHost != null && body.contains('=')) {
            collected[fallbackHost] = body.replace("\n", " ").trim()
        }

        if (collected.isEmpty()) return null
        collected.forEach { (host, raw) ->
            if (raw.isNotBlank() && host.isNotBlank()) {
                CookieStore.put(host, raw)
                hosts++
                cookies++
            }
        }
        YLog.i("authport", "导入登录态：$hosts 个域名")
        return Result(true, hosts, cookies, 0, "导入了 $hosts 个域名的 Cookie")
    }
}
