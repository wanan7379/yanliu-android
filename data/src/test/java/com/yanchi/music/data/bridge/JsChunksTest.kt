package com.yanchi.music.data.bridge

import com.yanchi.music.core.bridge.JsChunks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 脚本源分片协议。用真机上那次失败的真实形状来钉：`VG.search` 返回一个小数组，
 * 序列化后不到 4,000 字节，只有第 0 片，`want=1`。
 */
class JsChunksTest {

    @Test
    fun singleChunkFromZeroJoins() {
        // 真机 2026-12-27：这里曾拼出空串，日志写「js 结束（拿到结果）：0 字节」，上层再报「返回的不是数组」
        val parts = mapOf(0 to """[{"id":"1","title":"歌"}]""")
        assertEquals("""[{"id":"1","title":"歌"}]""", JsChunks.join(1, parts))
    }

    @Test
    fun threeChunksKeepHead() {
        // 旧实现从 1 开始取，会把第 0 片整段丢掉 → JSON 从半截开始
        val parts = mapOf(0 to "HEAD", 1 to "-mid-", 2 to "-TAIL")
        assertEquals("HEAD-mid--TAIL", JsChunks.join(3, parts))
    }

    @Test
    fun missingChunkReturnsNullNotHalf() {
        val parts = mapOf(0 to "HEAD", 2 to "-TAIL")
        assertNull("缺片不能拼半截", JsChunks.join(3, parts))
        assertFalse(JsChunks.complete(3, parts))
    }

    @Test
    fun undeclaredCountIsNotACompletion() {
        assertNull(JsChunks.join(0, mapOf(0 to "x")))
        assertFalse(JsChunks.complete(0, mapOf(0 to "x")))
    }

    @Test
    fun outOfOrderChunksStillJoinInOrder() {
        val parts = mapOf(2 to "C", 0 to "A", 1 to "B")
        assertEquals("ABC", JsChunks.join(3, parts))
        assertTrue(JsChunks.complete(3, parts))
    }

    @Test
    fun chunkCountMatchesJsSideMath() {
        // JS: Math.max(1, Math.ceil(len/CH))
        assertEquals(1, JsChunks.count(0))
        assertEquals(1, JsChunks.count(4_000))
        assertEquals(2, JsChunks.count(4_001))
        assertEquals(3, JsChunks.count(9_000))
    }
}
