package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.delay
import java.net.URLEncoder

/**
 * 查询层：搜索、歌词、补时长。
 *
 * 三件事共用同一套东西——变量表、`boot` 引导、一次请求、字段规则——但出口不同：
 * 搜索出 [Song] 列表，歌词出一段 LRC 文本，补时长出一个毫秒数。
 *
 * 搜索这一段是配置语言里最绕的：退避（`retryOn`）、当空结果的状态码（`emptyOn`）、
 * 首词重搜（`retryFirstWord`）、补搜合并（`fallbacks`）。每一条都是某个站的具体毛病，
 * 注释里都写了是哪个站，别凭感觉删。
 */
internal class DeclQuery(
    private val cfg: SourceConfig,
    private val id: String,
    private val vars: DeclVars,
    private val net: DeclNet,
) {

    private val log: String get() = "decl/$id"

    /**
     * 搜索列表不带时长时补一次（蜻蜓、咪咕）。
     * 拿不到就 null，界面那一列继续 `--:--`，不编一个数字出来。
     */
    suspend fun enrichDuration(song: Song): Long? {
        val e = cfg.enrich ?: return null
        if (song.durationMs > 0L) return song.durationMs
        val ctx = vars.vars() + vars.songVars(song)
        val base = fill(e.url, ctx)
        val url = if (e.params.isEmpty()) base else base +
            (if (base.contains('?')) "&" else "?") +
            e.params.entries.joinToString("&") {
                "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(fill(it.value, ctx), "UTF-8")}"
            }
        val resp = runCatching { net.fetchWith(Http.client, url, e.headers, null) }.getOrElse { ex ->
            YLog.w(log, "$id 补时长失败（${song.title}）：${ex.message}")
            return null
        }
        if (!resp.ok) {
            YLog.w(log, "$id 补时长 HTTP ${resp.code}（${song.title}）")
            return null
        }
        val root = runCatching { AppJson.parseToJsonElement(resp.body) }.getOrNull() ?: return null
        val raw = JsonPath.text(root, e.durationPath)?.trim()?.toDoubleOrNull() ?: return null
        val ms = if (e.unit.equals("ms", true)) raw else raw * 1000.0
        return ms.toLong().takeIf { it > 0 }
    }

    /**
     * 歌词：配置里给了 `lyric` 段就走两步（找候选 → 下 LRC），没给就是没有歌词。
     *
     * 全程吞异常返回 null：歌词拿不到不该让播放页报错，和手写源的 `runCatching` 一致。
     */
    suspend fun lyric(song: Song): String? {
        val l = cfg.lyric ?: return null
        vars.ensure()
        return runCatching {
            val base = vars.vars() + vars.songVars(song)
            // 第一步可选：省略时直接拿曲目变量去下 LRC（5sing 的 newget 就是这样一条请求搞定）
            val ctx2 = l.searchUrl?.let { su ->
                val found = net.call(su, "GET", l.searchParams, l.searchHeaders, true, base)
                val root = AppJson.parseToJsonElement(found)
                val node = l.listPath?.let { JsonPath.pick(root, it) } ?: root
                val id = JsonPath.text(node, l.idPath) ?: return@runCatching null
                val key = JsonPath.text(node, l.keyPath).orEmpty()
                base + mapOf("id" to id, "key" to key)
            } ?: base
            // 有 body 就是 POST：音乐库的歌词是 `types=lyric…` 表单问出来的，没有 GET 这条路
            val got = net.call(
                l.downloadUrl,
                if (l.downloadBody.isEmpty()) "GET" else "POST",
                l.downloadParams, l.downloadHeaders, true, ctx2,
                body = l.downloadBody, contentType = l.downloadContentType,
            )
            // contentPath 留空 = 整串 body 就是歌词（直接给 .lrc 地址那种）；
            // 否则按路径从 JSON 里抠（`data.dynamicWords`），抠不到就认作没有歌词。
            val rawText = when {
                // 歌词就摆在详情页的某个 div 里（歌曲宝 / 放屁网），按选择器抠出来
                l.downloadSelector != null -> selectText(got, l.downloadSelector) ?: return@runCatching null
                l.contentPath.isBlank() -> got
                else -> JsonPath.text(AppJson.parseToJsonElement(got), l.contentPath)
                    ?: return@runCatching null
            }

            val text = if (l.base64) {
                // 用 JDK 的 Base64 而不是 android.util：后者在 JVM 单测里是 Stub，直接抛
                String(java.util.Base64.getMimeDecoder().decode(rawText), Charsets.UTF_8)
            } else rawText
            if (!text.contains(l.mustContain)) {
                // 拿到了东西但不是歌词（登录页 HTML、错误 JSON）：说清楚是哪一种，别默默返回 null
                YLog.w(log, "$id 歌词不含 ${l.mustContain}（${song.title}）：${text.take(60).replace("\n", " ")}")
                return@runCatching null
            }
            text
        }.onFailure {
            // 歌词失败不打扰用户，但必须留痕：以前这里连日志都没有，
            // 「10 首全 null」只能靠猜是站点拒了、路径写错了还是 mustContain 没命中
            YLog.w(log, "$id 歌词取不到（${song.title}）：${it.message}")
        }.getOrNull()
    }


    suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
        searchWith(cfg.search, keyword, page, size)

    /**
     * 用任意一段 [SearchConfig] 取一次数。搜索走 `cfg.search`，榜单走 `cfg.charts[i].search`，
     * 两者同形——这也是榜单能白拿翻页、补搜、`extraFields` 的原因。
     */
    suspend fun searchWith(s: SearchConfig, keyword: String, page: Int, size: Int): List<Song> {
        vars.ensure()

        // 返回 null 表示「这个状态码点过名要退避重试」，不是搜索失败
        var lastRetryCode = 0
        suspend fun attempt(
            word: String,
            params: Map<String, String>,
            bodyMap: Map<String, String>,
        ): List<Song>? {
            val ctx = vars.vars() + mapOf(
                "keyword" to word,
                "page" to page.toString(),
                "page1" to (page + 1).toString(),
                "offset" to (page * size).toString(),
                "size" to size.toString(),
            )

            val resp = net.callRaw(
                s.url, s.method, params, s.headers, s.raw, ctx, s.sign, bodyMap, s.contentType,
                via = s.via,
                // 搜索段自己能决定「别挂登录态」——QQ 搜索带 cookie 直接 500（见 SearchConfig.cookie）
                withCookie = s.cookie,
            )
            // 「搜不到」被站点写成 404 时按空结果处理，别让列表页弹出红色的接口故障
            if (!resp.ok) {
                if (resp.code in s.emptyOn) {
                    YLog.i(log, "$id 搜索无结果（HTTP ${resp.code}）：$word")
                    return emptyList()
                }
                // QQ 音乐这类「连打几次就 500」的风控，等一会儿再来比立刻把这行标红更有用
                if (resp.code in s.retryOn) {
                    lastRetryCode = resp.code
                    return null
                }
                throw Fails.http(id, resp.code, resp.body)
            }
            val body = resp.body
            if (body.isBlank()) throw Fails.schema("$id 返回了空 body")

            val rows = filterRows(rowsIn(body, s), s)
            val songs = rows.mapNotNull { mapSong(it, s, ctx) }
            val limit = s.limit?.let { fill(it, ctx).toIntOrNull() }
            return if (limit != null && limit > 0) songs.take(limit) else songs
        }

        suspend fun once(
            word: String,
            params: Map<String, String> = s.params,
            bodyMap: Map<String, String> = s.body,
        ): List<Song> {
            if (s.retryOn.isEmpty()) return attempt(word, params, bodyMap).orEmpty()
            var last = 0
            repeat(s.retryTimes.coerceIn(1, 5)) { i ->
                val got = attempt(word, params, bodyMap)
                if (got != null) return got
                last++
                if (i < s.retryTimes - 1) {
                    YLog.w(log, "$id 搜索命中退避码，${s.retryDelayMs}ms 后重试（第 ${i + 1} 次）")
                    delay(s.retryDelayMs)
                }
            }
            // 退避完还是被拒就照实报错：伪装成「没搜到」会让用户以为这歌没版权
            YLog.w(log, "$id 搜索退避 $last 次仍被拒（HTTP $lastRetryCode）")
            throw Fails.http(id, lastRetryCode, "退避 $last 次仍被拒")
        }

        var out = once(keyword)
        // 整串搜不到就用第一个词再搜一次（乐多多这种整串匹配的站），多打一次请求换命中率
        if (out.isEmpty() && s.retryFirstWord && keyword.contains(' ')) {
            val head = keyword.substringBefore(' ').trim()
            if (head.isNotEmpty()) out = once(head)
        }
        // 补搜：煎饼搜只给网易云一家的结果，条数太少就再把 QQ 那一路问一遍，合并去重
        for (fb in s.fallbacks) {
            if (fb.min != null && out.size >= fb.min) continue
            val more = runCatching { once(keyword, s.params + fb.params, s.body + fb.body) }
                .getOrElse { e ->
                    YLog.w(log, "$id 补搜失败：${e.message}")
                    emptyList()
                }
            if (more.isNotEmpty()) {
                val before = out.size
                out = (out + more).distinctBy { it.id }
                YLog.i(log, "$id 补搜 ${fb.params + fb.body} -> 多 ${out.size - before} 条")
            }
        }
        return out
    }

    private fun rowsIn(body: String, s: SearchConfig): List<DeclText.Row> = DeclText.rowsIn(body, s, id)

    private fun filterRows(rows: List<DeclText.Row>, s: SearchConfig): List<DeclText.Row> =
        DeclText.filterRows(rows, s, id)

    private fun mapSong(row: DeclText.Row, s: SearchConfig, ctx: Map<String, String> = emptyMap()): Song? =
        DeclText.mapSong(row, s, id, ctx)

    private fun selectText(html: String, selectors: String): String? = DeclText.selectText(html, selectors)

    private fun fill(tpl: String, ctx: Map<String, String>): String = DeclText.fill(tpl, ctx, id)
}
