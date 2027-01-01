package com.yanchi.music.ui.screens.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Release 正文的 Markdown 切块。
 *
 * 样本直接用 `release.yml` 真出过的那份（v0.27.18 的正文），用户截图里看到的
 * `| 项 | 值 |` 与 `---` 就是它没渲染的样子。
 */
class UpdateNotesTest {

    private val sample = """
        自 v0.27.17-333 以来的改动：

        - chore(release): 0.27.18 (334)
        - feat(live): 斗鱼批量查开播状态，逐条 betard 并限 12 条


        | 项 | 值 |
        |---|---|
        | versionCode | 334 |
        | 文件 | yanliu-v0.27.18-334.apk |
        | MD5 | `d260ccd978ceb225d4f4afc097cdd5ac` |
        | 架构 | arm64-v8a |
    """.trimIndent()

    @Test
    fun `列表与表格都成块 分隔行不画`() {
        val blocks = parseMarkdown(sample)
        val bullets = blocks.filterIsInstance<MdBlock.Bullet>()
        assertEquals(2, bullets.size)
        assertEquals("chore(release): 0.27.18 (334)", bullets[0].text)

        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        // 表头 1 行 + 4 行数据；`|---|---|` 不进表格
        assertEquals(5, table.rows.size)
        assertEquals(listOf("项", "值"), table.rows[0])
        assertEquals(listOf("versionCode", "334"), table.rows[1])
        // 行内代码的反引号保留在原文里，由 Renderer 在 inline 里剥
        assertEquals("`d260ccd978ceb225d4f4afc097cdd5ac`", table.rows[3][1])
    }

    @Test
    fun `空行不产块 标题按井号剥`() {
        val blocks = parseMarkdown("第一段\n\n\n## 小标题\n第二段")
        assertEquals(3, blocks.size)
        assertEquals("第一段", (blocks[0] as MdBlock.Paragraph).text)
        assertEquals("小标题", (blocks[1] as MdBlock.Heading).text)
        assertEquals("第二段", (blocks[2] as MdBlock.Paragraph).text)
    }

    @Test
    fun `星号列表与全空正文`() {
        val blocks = parseMarkdown("* a\n* b")
        assertEquals(listOf("a", "b"), blocks.filterIsInstance<MdBlock.Bullet>().map { it.text })
        assertTrue(parseMarkdown("").isEmpty())
        assertTrue(parseMarkdown("\n\n").isEmpty())
    }

    @Test
    fun `表格缺尾竖线也能切`() {
        val blocks = parseMarkdown("| a | b\n|---|---\n| 1 | 2")
        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), table.rows)
    }
}
