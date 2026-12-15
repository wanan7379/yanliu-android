package com.yanchi.music.ui.regress

import android.content.Context
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 解析器回归底座（B10）。
 *
 * 不是「读一份假响应对一遍字段」——念澄明确不要 fixture。这里跑的是**真实请求**：
 * 让每个已开着的源用同一个关键词搜一次，记录条数、字段完整度、耗时、失败原因，
 * 落成 `getExternalFilesDir/regress/latest.json`，宿主机 `tools/regress_sources.sh`
 * 一条命令触发 + 断言 + 非零退出码，CI 直接接得上。
 *
 * 判据只管「结构还在不在」：条数 > 0、id/title 非空、时长与封面各自记覆盖率（不强行要求，
 * 有的源本来就不给时长，覆盖率掉下去才是信号）。
 */
object SourceRegress {

    /**
     * 一个源的一条结果。
     *
     * [status] 三档，不是「非黑即白」：
     *  - `pass`：有结果且 id/title 都在；
     *  - `warn`：请求没报错但 0 条 —— 可能这个词在这个站本来就搜不到
     *    （实测：好听轻音乐网搜 "jay"、乐多多博客搜 "jay" 都是 0 条，站本身没问题），
     *    所以不判红，但单独列出来给人看；
     *  - `fail`：抛异常 / 字段缺失，这才是「源改版了」。
     */
    /**
     * 每源专属关键词。
     *
     * 为什么需要：这些站对「jay」这种通用词本身就不给结果，不是源坏了 ——
     * 实测 2026-12-15：
     *  - `htqyy`（轻音乐网）：`wd=jay` 0 条，`wd=钢琴/轻音乐/纯音乐` 各 36 条；
     *  - `leedodo`（WordPress 博客站）：`search=jay` 0 条，`search=音乐/吉他/钢琴` 各 12 条；
     *  - `yinyueku`：`name=jay` 2 条、`name=周杰伦` 0 条、`name=晴天` 18 条。
     * 用它们自己认的词跑，回归才是在测「结构还在不在」，而不是在测「这个词有没有货」。
     */
    val PER_SOURCE_QUERY = mapOf(
        "htqyy" to "钢琴",
        "leedodo" to "音乐",
        "yinyueku" to "晴天",
    )

    data class Row(
        val id: String,
        val status: String,
        /** 这一条实际用的关键词（不是全局 query）；写进报告，断言脚本能看出用的是哪个词 */
        val query: String,
        val n: Int,
        val durationOk: Int,
        val coverOk: Int,
        val ms: Long,
        val error: String?,
    )

    suspend fun run(
        context: Context,
        query: String,
        sources: List<MusicSource>,
    ): List<Row> {
        val rows = coroutineScope {
            sources.map { src ->
                async(Dispatchers.IO) {
                    val used = PER_SOURCE_QUERY[src.id] ?: query
                    val t0 = System.currentTimeMillis()
                    val got = runCatching { src.search(used, size = 12) }
                    val ms = System.currentTimeMillis() - t0
                    val list = got.getOrNull()
                    if (list == null) {
                        val err = got.exceptionOrNull()
                        Row(src.id, "fail", used, 0, 0, 0, ms, err?.message ?: err?.javaClass?.simpleName ?: "失败")
                    } else {
                        val n = list.size
                        val durOk = list.count { it.durationMs > 0L }
                        val coverOk = list.count { !it.coverUrl.isNullOrBlank() }
                        val idBad = list.count { it.id.isBlank() || it.title.isBlank() }
                        when {
                            idBad > 0 -> Row(src.id, "fail", used, n, durOk, coverOk, ms, "$idBad 条 id/title 为空")
                            n == 0 -> Row(src.id, "warn", used, 0, 0, 0, ms, "0 条（「$used」在这个站搜不到）")
                            else -> Row(src.id, "pass", used, n, durOk, coverOk, ms, null)
                        }
                    }
                }
            }.awaitAll()
        }

        for (r in rows) {
            when (r.status) {
                "pass" -> YLog.i(
                    "regress",
                    "${r.id} ok [${r.query}] n=${r.n} 时长=${r.durationOk}/${r.n} 封面=${r.coverOk}/${r.n} ${r.ms}ms",
                )
                "warn" -> YLog.i("regress", "${r.id} 0 条 [${r.query}] ${r.ms}ms（不判红：这个词在这个站本来就没货）")
                else -> YLog.w("regress", "${r.id} 失败 n=${r.n} ${r.ms}ms -> ${r.error}")
            }
        }
        val okCount = rows.count { it.status == "pass" }
        val warnCount = rows.count { it.status == "warn" }
        val failCount = rows.count { it.status == "fail" }
        YLog.i("regress", "汇总 $query：${rows.size} 源 -> $okCount ok / $warnCount 空 / $failCount 失败")

        val json = buildJson(query, rows)
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "regress").apply { mkdirs() }
        val f = File(dir, "latest.json")
        runCatching { f.writeText(json) }
            .onSuccess { YLog.i("regress", "报告已写入 ${f.absolutePath} ${f.length()} 字节") }
            .onFailure { YLog.w("regress", "报告写入失败：${it.message}") }
        return rows
    }

    private fun buildJson(query: String, rows: List<Row>): String = buildString {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        append("{\"time\":\"").append(time)
        append("\",\"query\":").append(quote(query))
        append(",\"total\":").append(rows.size)
        append(",\"ok\":").append(rows.count { it.status == "pass" })
        append(",\"warn\":").append(rows.count { it.status == "warn" })
        append(",\"fail\":").append(rows.count { it.status == "fail" })
        append(",\"sources\":[")
        rows.forEachIndexed { i, r ->
            if (i > 0) append(',')
            append("{\"id\":").append(quote(r.id))
            append(",\"query\":").append(quote(r.query))
            append(",\"status\":").append(quote(r.status))
            append(",\"ok\":").append(r.status == "pass")
            append(",\"n\":").append(r.n)
            append(",\"durationOk\":").append(r.durationOk)
            append(",\"coverOk\":").append(r.coverOk)
            append(",\"ms\":").append(r.ms)
            append(",\"error\":").append(if (r.error == null) "null" else quote(r.error))
            append('}')
        }
        append("]}")
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }
}
