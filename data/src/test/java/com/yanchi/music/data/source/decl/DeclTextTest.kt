package com.yanchi.music.data.source.decl

import com.yanchi.music.core.source.SourceFail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 取值层（[DeclText]）的**离线**用例。
 *
 * 为什么单独写这一套：`DeclarativeSourceTest` 全部要连真实站点，站点一 503、出口 IP 一被限流，
 * 12 个用例会同时红，红的分不清是搬坏了还是网断了。取值层是纯函数——路径、正则、加工管道
 * 顺序、时长单位、模板编码，这些「改错了会静默少几条结果」的地方必须有不依赖网络的判据。
 *
 * 这里**不 mock 网络**（它这一层本来就没有网络），输入是构造的字符串，断言的是语义规则，
 * 不是「某站今天返回什么」。
 */
class DeclTextTest {

    private fun rule(
        path: String? = null,
        pattern: String? = null,
        group: Int? = null,
        selector: String? = null,
        attr: String? = null,
        trim: Boolean = true,
        stripTags: Boolean = false,
        before: String? = null,
        replace: List<Pair<String, String>> = emptyList(),
        decode: String? = null,
        thenPath: String? = null,
        thenPattern: String? = null,
        prefix: String = "",
        suffix: String = "",
        join: String = "",
        fixed: String? = null,
        default: String? = null,
        required: Boolean = false,
        unit: String? = null,
    ) = FieldRule(
        path = path, pattern = pattern, group = group, selector = selector, attr = attr,
        trim = trim, stripTags = stripTags, before = before, replace = replace, decode = decode,
        thenPath = thenPath, thenPattern = thenPattern, prefix = prefix, suffix = suffix, join = join,
        fixed = fixed, default = default, required = required, unit = unit,
    )

    private fun sc(
        fields: Map<String, FieldRule>,
        listPath: String? = null,
        regexItems: String? = null,
        domItems: String? = null,
        coverBase: String? = null,
        extraFields: Map<String, FieldRule> = emptyMap(),
    ) = SearchConfig(
        url = "https://example.com/search",
        method = "GET",
        params = emptyMap(),
        headers = emptyMap(),
        raw = false,
        limit = null,
        fields = fields,
        coverBase = coverBase,
        listPath = listPath,
        regexItems = regexItems,
        regexDotall = true,
        regexMultiLine = false,
        domItems = domItems,
        extraFields = extraFields,
    )

    // ---------------- 模板 ----------------

    @Test
    fun `模板：普通变量原样替换`() {
        assertEquals("晴天-1", DeclText.fill("${'$'}{kw}-${'$'}{page}", mapOf("kw" to "晴天", "page" to "1"), "s"))
    }

    @Test
    fun `模板：path 修饰符把斜杠编掉，空格是 %20 不是加号`() {
        // 中文也要编（URL 里不能有裸中文），斜杠编成 %2F、空格是 %20 不是 +（`+` 在路径段里不还原成空格）
        val got = DeclText.fill("${'$'}{kw:path}", mapOf("kw" to "另类/独立 x"), "s")
        assertEquals("%E5%8F%A6%E7%B1%BB%2F%E7%8B%AC%E7%AB%8B%20x", got)
        assertEquals("a%2Fb%20c", DeclText.fill("${'$'}{kw:path}", mapOf("kw" to "a/b c"), "s"))
    }

    @Test
    fun `模板：q 修饰符按 query 编码，空格是加号`() {
        assertEquals("a+b", DeclText.fill("${'$'}{kw:q}", mapOf("kw" to "a b"), "s"))
    }

    @Test
    fun `模板：变量没定义要立刻炸，不许把占位符发出去`() {
        try {
            DeclText.fill("${'$'}{nope}", emptyMap(), "srcx")
            fail("缺变量不该安静返回")
        } catch (e: SourceFail) {
            assertTrue("报错要带源名，真机才查得下去", e.message!!.contains("srcx"))
            assertTrue(e.message!!.contains("nope"))
        }
    }

    @Test
    fun `模板：不认识的修饰符也要炸`() {
        try {
            DeclText.fill("${'$'}{kw:base64}", mapOf("kw" to "a"), "s")
            fail()
        } catch (e: SourceFail) {
            assertTrue(e.message!!.contains("base64"))
        }
    }

    @Test
    fun `模板宽容版：缺变量就原样留着`() {
        assertEquals("${'$'}{nope}/x", DeclText.fillSoft("${'$'}{nope}/x", emptyMap(), "s"))
        assertEquals("晴/x", DeclText.fillSoft("${'$'}{kw}/x", mapOf("kw" to "晴"), "s"))
    }

    // ---------------- 行切分 ----------------

    @Test
    fun `json 行：按 listPath 取数组`() {
        val body = """{"data":{"list":[{"id":1},{"id":2}]}}"""
        val rows = DeclText.rowsIn(body, sc(emptyMap(), listPath = "data.list"), "s")
        assertEquals(2, rows.size)
        assertTrue(rows[0] is DeclText.Row.Json)
    }

    @Test
    fun `json 行：路径不中就是空表，不抛`() {
        val rows = DeclText.rowsIn("""{"data":{}}""", sc(emptyMap(), listPath = "data.list"), "s")
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `正则行：一条一个 match`() {
        val body = "id=1;id=2;id=3"
        val rows = DeclText.rowsIn(body, sc(emptyMap(), regexItems = """id=(\d+)"""), "s")
        assertEquals(3, rows.size)
        assertEquals("2", (rows[1] as DeclText.Row.Regex).m.groupValues[1])
    }

    @Test
    fun `正则写错要报源名，不许静默空表`() {
        try {
            DeclText.rowsIn("x", sc(emptyMap(), regexItems = "(["), "srcbad")
            fail()
        } catch (e: SourceFail) {
            assertTrue(e.message!!.contains("srcbad"))
        }
    }

    @Test
    fun `dom 行：选择器命中几个就是几行`() {
        val body = """<div class="i"><a href="/s/1">A</a></div><div class="i"><a href="/s/2">B</a></div>"""
        val rows = DeclText.rowsIn(body, sc(emptyMap(), domItems = "div.i"), "s")
        assertEquals(2, rows.size)
    }

    // ---------------- 取值 ----------------

    @Test
    fun `取值：json 路径 + 分组 + 加工`() {
        val r = rule(path = "name", pattern = """《(.+?)》""")
        val json = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"name":"《晴天》- 周杰伦"}"""),
        )
        assertEquals("晴天", DeclText.fieldOf(json, sc(mapOf("title" to r)), "title", "s"))
    }

    @Test
    fun `取值：fixed 优先于路径（fieldOf 原样返回，mapSong 才过加工）`() {
        val r = rule(path = "name", fixed = "  写死的  ", trim = true)
        val json = DeclText.Row.Json(kotlinx.serialization.json.Json.parseToJsonElement("""{"name":"路径里的"}"""))
        // 这是原行为：fieldOf 的 fixed 不加工，只有 mapSong 的 value() 会 fillSoft + clean
        assertEquals("  写死的  ", DeclText.fieldOf(json, sc(mapOf("k" to r)), "k", "s"))

        val s = sc(mapOf("id" to rule(path = "id"), "title" to rule(path = "name", fixed = "  写死的  ")))
        val row = DeclText.Row.Json(kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"1","name":"x"}"""))
        assertEquals("写死的", DeclText.mapSong(row, s, "s")!!.title)
    }

    @Test
    fun `取值：都没有就落 default`() {
        val r = rule(path = "nope", default = "未知")
        val json = DeclText.Row.Json(kotlinx.serialization.json.Json.parseToJsonElement("{}"))
        assertEquals("未知", DeclText.fieldOf(json, sc(mapOf("k" to r)), "k", "s"))
    }

    @Test
    fun `加工：去标签 + 实体 + before 截断 + replace`() {
        val r = rule(
            path = "t", stripTags = true, before = "&",
            replace = listOf("H" to "#"),
        )
        val json = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"t":"<b>A&amp;B</b> 周杰伦&x=1"}"""),
        )
        // 先去标签 → A&amp;B 周杰伦&x=1 → 解实体 → A&B 周杰伦&x=1 → before("&") → A
        assertEquals("A", DeclText.fieldOf(json, sc(mapOf("k" to r)), "k", "s"))
    }

    @Test
    fun `加工：prefix 与 suffix 在 trim 之后拼上`() {
        val r = rule(path = "mid", prefix = "https://y.gtimg.cn/", suffix = ".jpg")
        val json = DeclText.Row.Json(kotlinx.serialization.json.Json.parseToJsonElement("""{"mid":" 003abc "}"""))
        assertEquals("https://y.gtimg.cn/003abc.jpg", DeclText.fieldOf(json, sc(mapOf("k" to r)), "k", "s"))
    }

    @Test
    fun `加工：thenPattern 是第二次抠，抠不到算空`() {
        val ok = rule(path = "u", thenPattern = """pwd_id=(\w+)""")
        val j1 = DeclText.Row.Json(kotlinx.serialization.json.Json.parseToJsonElement("""{"u":"/s/abc?pwd_id=zz9"}"""))
        assertEquals("zz9", DeclText.fieldOf(j1, sc(mapOf("k" to ok)), "k", "s"))
        val bad = rule(path = "u", thenPattern = """pwd_id=(\w+)""")
        val j2 = DeclText.Row.Json(kotlinx.serialization.json.Json.parseToJsonElement("""{"u":"/s/abc"}"""))
        assertNull(DeclText.fieldOf(j2, sc(mapOf("k" to bad)), "k", "s"))
    }

    @Test
    fun `加工：base64 字段解码，标准与 url-safe 都认`() {
        val std = rule(path = "e", decode = "base64")
        val j = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"e":"eyJhcSI6IjEyOCJ9"}"""),
        )
        assertEquals("""{"aq":"128"}""", DeclText.fieldOf(j, sc(mapOf("k" to std)), "k", "s"))
        // url-safe：`-` `_` 也要能解
        val urlSafe = rule(path = "e", decode = "base64")
        val j2 = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"e":"Pz4-Pg"}"""),
        )
        // base64url 的 `-` 在标准字母表里非法，必须回落到 URL-safe 解码器
        assertEquals("?>>>", DeclText.fieldOf(j2, sc(mapOf("k" to urlSafe)), "k", "s"))
    }

    @Test
    fun `加工：不认识的解码算法要炸，不许悄悄返回原文`() {
        try {
            DeclText.decodeField("abc", "rot13", "s")
            fail()
        } catch (e: SourceFail) {
            assertTrue(e.message!!.contains("rot13"))
        }
    }

    @Test
    fun `join：整列拼起来`() {
        val r = rule(path = "artist[*].name", join = "、")
        val j = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"artist":[{"name":"周杰伦"},{"name":"方文山"}]}""",
            ),
        )
        assertEquals("周杰伦、方文山", DeclText.fieldOf(j, sc(mapOf("k" to r)), "k", "s"))
    }

    @Test
    fun `extract：pattern、selector、path 三种入口`() {
        assertEquals("42", DeclText.extractFrom("""id\":42""", rule(pattern = """id\\?":(\d+)"""), "s"))
        assertEquals("文字", DeclText.extractFrom("<div id='x'>文字</div>", rule(selector = "#x"), "s"))
        assertEquals("v", DeclText.extractFrom("""{"a":{"b":"v"}}""", rule(path = "a.b"), "s"))
    }

    @Test
    fun `extract：selector 取到属性后再按 pattern 抠一段`() {
        val r = rule(selector = "a.share", attr = "data-url", pattern = """/s/(\w+)""")
        val html = """<a class="share" data-url="/s/pwd123?x=1">分享</a>"""
        assertEquals("pwd123", DeclText.extractFrom(html, r, "s"))
    }

    @Test
    fun `extract：thenPath 能还原被转义的 JSON 串`() {
        val r = rule(pattern = """JSON.parse\('(.+?)'\)""", thenPath = "data.id")
        val body = """<script>var a = JSON.parse('{\u0022data\u0022:{\u0022id\u0022:\u002277\u0022}}')</script>"""
        assertEquals("77", DeclText.extractFrom(body, r, "s"))
    }

    // ---------------- 行 → Song ----------------

    @Test
    fun `mapSong：缺 id 或 title 就丢掉这一行`() {
        val s = sc(mapOf("id" to rule(path = "id"), "title" to rule(path = "title")))
        val noTitle = DeclText.Row.Json(kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"1"}"""))
        assertNull(DeclText.mapSong(noTitle, s, "s"))
    }

    @Test
    fun `mapSong：relative cover 用 coverBase 拼绝对地址`() {
        val s = sc(
            mapOf(
                "id" to rule(path = "id"), "title" to rule(path = "title"), "cover" to rule(path = "pic"),
            ),
            coverBase = "https://img.example.com/",
        )
        val row = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"9","title":"T","pic":"/a/b.jpg"}"""),
        )
        val song = DeclText.mapSong(row, s, "src1")!!
        assertEquals("https://img.example.com/a/b.jpg", song.coverUrl)
        assertEquals("src1", song.sourceId)
    }

    @Test
    fun `mapSong：extraFields 拼成 JSON，引号要转义`() {
        val s = sc(
            mapOf("id" to rule(path = "id"), "title" to rule(path = "title")),
            extraFields = mapOf("hq" to rule(path = "url_hq"), "n" to rule(path = "note")),
        )
        val row = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"id":"1","title":"T","url_hq":"http://a/1.flac","note":"he said \"hi\""}""",
            ),
        )
        val extra = DeclText.mapSong(row, s, "s")!!.extra
        // 合法 JSON，且反斜杠被转义过
        val obj = Json.parseToJsonElement(extra).jsonObject
        assertEquals("http://a/1.flac", obj["hq"]?.jsonPrimitive?.content)
        assertTrue(extra.contains("\\\""))
    }

    @Test
    fun `mapSong：duration 支持 mmss 与 ms`() {
        val mm = sc(
            mapOf(
                "id" to rule(path = "id"), "title" to rule(path = "title"),
                "duration" to rule(path = "d", unit = "mmss"),
            ),
        )
        val row = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"1","title":"T","d":"03:45"}"""),
        )
        assertEquals(225_000L, DeclText.mapSong(row, mm, "s")!!.durationMs)

        val ms = sc(
            mapOf(
                "id" to rule(path = "id"), "title" to rule(path = "title"),
                "duration" to rule(path = "d", unit = "ms"),
            ),
        )
        val row2 = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"1","title":"T","d":"30000"}"""),
        )
        assertEquals(30_000L, DeclText.mapSong(row2, ms, "s")!!.durationMs)
    }

    @Test
    fun `mapSong：required 字段缺一个整行丢掉`() {
        val s = sc(
            mapOf(
                "id" to rule(path = "id"), "title" to rule(path = "title"),
                "artist" to rule(path = "singer", required = true),
            ),
        )
        val row = DeclText.Row.Json(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"1","title":"T"}"""),
        )
        assertNull(DeclText.mapSong(row, s, "s"))
    }

    @Test
    fun `mapSong：paid 认 1 与 true`() {
        val s = sc(mapOf("id" to rule(path = "id"), "title" to rule(path = "title"), "paid" to rule(path = "p")))
        val j = kotlinx.serialization.json.Json
        assertEquals(true, DeclText.mapSong(DeclText.Row.Json(j.parseToJsonElement("""{"id":"1","title":"T","p":"1"}""")), s, "s")!!.paid)
        assertEquals(true, DeclText.mapSong(DeclText.Row.Json(j.parseToJsonElement("""{"id":"1","title":"T","p":"TRUE"}""")), s, "s")!!.paid)
        assertEquals(false, DeclText.mapSong(DeclText.Row.Json(j.parseToJsonElement("""{"id":"1","title":"T"}""")), s, "s")!!.paid)
    }

    // ---------------- 时长 ----------------

    @Test
    fun `时长：秒、毫秒、mmss、纯数字串、时分秒`() {
        assertEquals(180_000L, DeclText.toMillis("180", "sec"))
        assertEquals(180_000L, DeclText.toMillis("180", null))
        assertEquals(900L, DeclText.toMillis("900", "ms"))
        assertEquals(225_000L, DeclText.toMillis("03:45", "mmss"))
        assertEquals(3_726_000L, DeclText.toMillis("1:02:06", "mmss"))
        assertEquals(225_000L, DeclText.mmss("225"))
        assertEquals(0L, DeclText.toMillis("not a number", "sec"))
    }

    // ---------------- HTML → 文本 ----------------

    @Test
    fun `selectText：br 换成换行，别把 LRC 挤成一行`() {
        val html = """<div id="lrc">第一行<br/>第二行<br>第三行</div>"""
        assertEquals("第一行\n第二行\n第三行", DeclText.selectText(html, "#lrc"))
    }

    @Test
    fun `selectText：a 不中就用 b，全不中返回 null`() {
        val html = """<p class="b">拿到</p>"""
        assertEquals("拿到", DeclText.selectText(html, "#nope|p.b"))
        assertNull(DeclText.selectText(html, "#nope|span.x"))
    }

    @Test
    fun `md5 与 uuid 变量用得到：md5 是 32 位十六进制`() {
        val h = DeclText.md5("abc")
        assertEquals(32, h.length)
        assertEquals("900150983cd24fb0d6963f7d28e17f72", h)
    }

    @Test
    fun `加工后为空返回 null，别把空串当取到了`() {
        val r = rule(path = "t", stripTags = true)
        val j = DeclText.Row.Json(kotlinx.serialization.json.Json.parseToJsonElement("""{"t":"<b></b>"}"""))
        assertNull(DeclText.fieldOf(j, sc(mapOf("k" to r)), "k", "s"))
    }

    @Test
    fun `正则行取值：不给 group 就用整段 match`() {
        val rows = DeclText.rowsIn("abc-123", sc(emptyMap(), regexItems = """\d{3}"""), "s")
        val r = rule()
        assertEquals("123", DeclText.fieldOf(rows.first(), sc(mapOf("k" to r)), "k", "s"))
    }

    @Test
    fun `dom 行取值：undefined 与文本都能取`() {
        val html = """<li class="s"><span class="n">歌名</span><a href="/p/7">链接</a></li>"""
        val rows = DeclText.rowsIn(html, sc(emptyMap(), domItems = "li.s"), "s")
        val row = rows.first()
        assertEquals("歌名", DeclText.fieldOf(row, sc(mapOf("t" to rule(selector = "span.n"))), "t", "s"))
        assertEquals("/p/7", DeclText.fieldOf(row, sc(mapOf("u" to rule(selector = "a", attr = "href"))), "u", "s"))
        assertNotNull(row)
    }
}
