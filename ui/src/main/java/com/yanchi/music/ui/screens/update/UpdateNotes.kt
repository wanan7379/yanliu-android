package com.yanchi.music.ui.screens.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Release 正文的**最小 Markdown 渲染**。
 *
 * 为什么不引第三方：`release.yml` 生成的正文只用到四种语法 —— 普通段落、`- ` 列表、
 * `| a | b |` 表格、行内 `` `代码` ``，再加偶尔的 `**加粗**`。引一个 md 库为了这四样
 * 不值当（还多一份 lint/混淆负担）。
 *
 * 为什么必须渲染：这段正文以前是原样塞进 `Text` 的，用户看到的是
 * `| 项 | 值 |`、`|---|---|` 和一堆 `-`（v0.27.18 更新的截图就是这样）。
 */
@Composable
fun ReleaseNotesText(
    notes: String,
    fontSize: TextUnit,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(notes) { parseMarkdown(notes) }
    Column(modifier) {
        blocks.forEachIndexed { i, block ->
            if (i > 0) Spacer(Modifier.height(blankAfter(blocks[i - 1], block)))
            when (block) {
                is MdBlock.Heading -> Text(
                    text = inline(block.text),
                    fontSize = (fontSize.value + 2).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = color,
                )
                is MdBlock.Bullet -> Row(Modifier.fillMaxWidth()) {
                    Text("·", fontSize = fontSize, color = color)
                    Spacer(Modifier.width(6.dp))
                    Text(inline(block.text), fontSize = fontSize, color = color)
                }
                is MdBlock.Table -> MdTable(block.rows, fontSize, color)
                is MdBlock.Paragraph -> Text(
                    text = inline(block.text),
                    fontSize = fontSize,
                    color = color,
                )
            }
        }
    }
}

/** 段落间距：标题与表格前后宽一点，其余统一 4dp —— 跟站点正文的手感对齐，别做成一堆散块 */
private fun blankAfter(prev: MdBlock, next: MdBlock): Dp = when {
    prev is MdBlock.Heading || next is MdBlock.Heading -> 8.dp
    prev is MdBlock.Table || next is MdBlock.Table -> 8.dp
    else -> 4.dp
}

/** `sa` 单元格：左列窄（键名）、右列宽（值），首行当表头 */
@Composable
private fun MdTable(rows: List<List<String>>, fontSize: TextUnit, color: Color) {
    if (rows.isEmpty()) return
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        rows.forEachIndexed { index, cells ->
            val header = index == 0
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp, horizontal = 2.dp),
            ) {
                cells.forEachIndexed { c, cell ->
                    Text(
                        text = inline(cell),
                        fontSize = fontSize,
                        color = if (header) color else color.copy(alpha = 0.85f),
                        fontWeight = if (header) FontWeight.Medium else FontWeight.Normal,
                        // 两列时 2:5（键短值长）；其它列数均分
                        modifier = if (cells.size == 2) {
                            Modifier.weight(if (c == 0) 2f else 5f)
                        } else {
                            Modifier.weight(1f)
                        },
                    )
                }
            }
        }
    }
}

/** 正文块。顺序即渲染顺序，不做嵌套（这四类语法本来也不嵌套） */
internal sealed interface MdBlock {
    data class Heading(val text: String) : MdBlock
    data class Bullet(val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Table(val rows: List<List<String>>) : MdBlock
}

/**
 * 逐行切块。
 *
 * 注意两件事：
 * 1. 表格的每个 `|` 行都要先跳过 `|---|` 分隔行，否则用户会看到一排横线；
 * 2. `**` 包裹的整行（如 `**自 v0.27.17-333 以来的改动：**`）当段落处理，加粗在 [inline] 里做。
 */
internal fun parseMarkdown(src: String): List<MdBlock> {
    val out = ArrayList<MdBlock>()
    val table = ArrayList<List<String>>()
    fun flushTable() {
        if (table.isNotEmpty()) {
            out += MdBlock.Table(table.toList())
            table.clear()
        }
    }
    src.lineSequence().forEach { rawLine ->
        val line = rawLine.trimEnd()
        val t = line.trim()
        when {
            t.isEmpty() -> flushTable()
            t.startsWith("|") -> {
                val cells = splitRow(t)
                // `|---|---|` / `|:--|--:|` 这类分隔行不是数据
                if (cells.isNotEmpty() && cells.all { it.isBlank() || it.all { c -> c == '-' || c == ':' } }) {
                    return@forEach
                }
                table += cells
            }
            t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ") -> {
                flushTable()
                out += MdBlock.Bullet(t.drop(2).trim())
            }
            t.startsWith("#") -> {
                flushTable()
                out += MdBlock.Heading(t.trimStart('#').trim())
            }
            else -> {
                flushTable()
                // 围栏代码块的三引号本身不画（正文里没有，防御一下）
                if (t.startsWith("```")) return@forEach
                out += MdBlock.Paragraph(t)
            }
        }
    }
    flushTable()
    return out
}

/** `| a | b |` → `["a","b"]`；首尾的空列去掉 */
private fun splitRow(line: String): List<String> {
    val body = line.removePrefix("|").removeSuffix("|")
    return body.split('|').map { it.trim() }
}

/**
 * 行内语法：`` `code` `` 走等宽 + 淡底，`**bold**` 加粗，`[text](url)` 只留 text（点不开，
 * 弹窗里不值得为一条链接挂 `openUri`，何况 Release 正文里的链接都是仓库地址）。
 */
private fun inline(src: String): AnnotatedString {
    val url = Regex("""\[([^\]]+)]\((https?://[^)]+)\)""")
    return buildAnnotatedString {
        var i = 0
        while (i < src.length) {
            val rest = src.substring(i)
            val codeAt = rest.indexOf('`')
            val boldAt = rest.indexOf("**")
            val linkAt = Regex("""^\[([^\]]+)]""").find(rest)?.range?.first ?: -1
            val next = listOf(codeAt, boldAt, linkAt).filter { it >= 0 }.minOrNull()
            if (next == null) {
                append(rest)
                break
            }
            if (next > 0) append(rest.substring(0, next))
            when (next) {
                codeAt -> {
                    val end = rest.indexOf('`', codeAt + 1)
                    if (end < 0) {
                        append(rest.substring(codeAt))
                        break
                    }
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
                        append(rest.substring(codeAt + 1, end))
                    }
                    i += end + 1
                }
                boldAt -> {
                    val end = rest.indexOf("**", boldAt + 2)
                    if (end < 0) {
                        append(rest.substring(boldAt))
                        break
                    }
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(rest.substring(boldAt + 2, end))
                    }
                    i += end + 2
                }
                else -> {
                    val m = url.find(rest)
                    if (m == null || m.range.first != 0) {
                        append(rest.substring(0, 1))
                        i += 1
                    } else {
                        append(m.groupValues[1])
                        i += m.value.length
                    }
                }
            }
        }
    }
}
