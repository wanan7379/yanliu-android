package com.yanchi.music.core.json

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class AppJsonTest {

    @Serializable
    private data class Demo(
        val name: String = "",
        val count: Int = 0,
    )

    @Test
    fun `未知字段被忽略_缺省字段用默认值`() {
        val demo = AppJson.decodeFromString<Demo>(
            """{"name":"砚听","count":3,"extra":{"nested":true},"list":[1,2,3]}"""
        )
        assertEquals("砚听", demo.name)
        assertEquals(3, demo.count)
    }

    @Test
    fun `宽松模式允许未加引号的字符串值`() {
        val obj = AppJson.parseToJsonElement("""{"name": yanting, "count": 7}""").jsonObject
        assertEquals("yanting", obj["name"]?.jsonPrimitive?.content)
        assertEquals("7", obj["count"]?.jsonPrimitive?.content)
    }

    @Test
    fun `宽松模式可直接解码未加引号的字符串`() {
        val demo = AppJson.decodeFromString<Demo>("""{"name": yanting}""")
        assertEquals("yanting", demo.name)
        assertEquals(0, demo.count)
    }
}
