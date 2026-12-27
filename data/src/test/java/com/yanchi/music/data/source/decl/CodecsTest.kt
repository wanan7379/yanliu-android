package com.yanchi.music.data.source.decl

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编解码注册表：框架只留一张表，站点算法由源/插件注册进来。
 * 这里只验「表」的行为，不验具体算法（咪咕那套另有真实请求测）。
 */
class CodecsTest {

    @Test
    fun miguIsRegisteredOutOfTheBox() {
        val c = Codecs.get("migu")
        assertNotNull("migu 必须是内置注册项，否则 migu.json 装载即挂", c)
        assertArrayEquals("MIGU".toByteArray(), Codecs.get("MIGU")?.name?.uppercase()?.toByteArray())
    }

    @Test
    fun nullAndNoneMeanNoCodec() {
        assertNull(Codecs.get(null))
        assertNull(Codecs.get(""))
        assertNull(Codecs.get("  "))
        assertNull(Codecs.get("none"))
        assertNull(Codecs.get("NONE"))
    }

    @Test
    fun unknownNameIsNotSilentlyIgnored() {
        // 表里没有就是 null —— 由调用方（DeclNet）决定报错，不允许「静默当不处理」
        assertNull(Codecs.get("no-such-codec"))
        assertTrue(Codecs.names().contains("migu"))
    }

    @Test
    fun pluginCanRegisterAndOverride() {
        val upper = object : Codec {
            override val name: String get() = "test-upper"
            override fun decode(bytes: ByteArray, header: (String) -> String?): ByteArray =
                String(bytes).uppercase().toByteArray()
            override fun encode(body: ByteArray): ByteArray? = body.reversedArray()
        }
        Codecs.register(upper)
        val got = Codecs.get("TEST-UPPER")
        assertNotNull(got)
        assertArrayEquals("ABC".toByteArray(), got!!.decode("abc".toByteArray()) { null })
        assertArrayEquals(byteArrayOf(3, 2, 1), got.encode(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun codecCanLeaveBodyUntouched() {
        // migu 只加密响应；encode 返回 null 表示「不管请求体」，调用方原样发
        assertNull(Codecs.get("migu")!!.encode("a=1".toByteArray()))
    }
}
