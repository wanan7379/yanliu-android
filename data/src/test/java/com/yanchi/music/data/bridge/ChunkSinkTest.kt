package com.yanchi.music.data.bridge

import com.yanchi.music.core.bridge.ChunkSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分片收集器：两条回传通道（`@JavascriptInterface` 桥 / `console.log` 兜底）喂同一个 sink。
 *
 * 这里钉的是三件事：乱序收齐能拼、越界与重复不污染、完成只回调一次。
 */
class ChunkSinkTest {

    private class Rec {
        val out = ArrayList<String>()
        val sink = ChunkSink { out += it }
    }

    @Test
    fun chunksInAnyOrderJoinOnce() {
        val r = Rec()
        r.sink.declare(2)
        r.sink.accept(1, 2, "-B")
        assertTrue(r.out.isEmpty())
        r.sink.accept(0, 2, "A-")
        assertEquals(listOf("A--B"), r.out)
        assertEquals(1, r.out.size)
    }

    @Test
    fun outOfRangeChunkIsDropped() {
        val r = Rec()
        r.sink.declare(1)
        r.sink.accept(1, 1, "越界")
        assertEquals(0, r.sink.received())
        assertFalse(r.sink.isFinished())
        r.sink.accept(0, 1, "正文")
        assertEquals(listOf("正文"), r.out)
    }

    @Test
    fun mismatchedTotalIsDropped() {
        // 声明 3 片，来了一片自称 2 片的：别的脚本混进来了，不能算进结果
        val r = Rec()
        r.sink.declare(3)
        r.sink.accept(0, 2, "冒充")
        assertEquals(0, r.sink.received())
    }

    @Test
    fun duplicateChunkDoesNotDoubleFire() {
        val r = Rec()
        r.sink.declare(1)
        r.sink.accept(0, 1, "结果")
        r.sink.accept(0, 1, "结果")
        assertEquals(1, r.out.size)
        assertEquals("结果", r.out[0])
    }

    @Test
    fun resetClearsPreviousRound() {
        val r = Rec()
        r.sink.declare(2)
        r.sink.accept(0, 2, "上一轮")
        r.sink.reset()
        assertEquals(0, r.sink.received())
        assertEquals(0, r.sink.expected())
        r.sink.accept(0, 1, "新一轮")
        assertEquals(listOf("新一轮"), r.out)
    }

    @Test
    fun emptyPayloadStillCountsAsAChunk() {
        // 脚本返回空字符串时 JSON 序列化是 `""`，不是空片；但真的空片也不能被当成「没收」卡住
        val r = Rec()
        r.sink.declare(1)
        r.sink.accept(0, 1, "")
        assertEquals(listOf(""), r.out)
    }
}
