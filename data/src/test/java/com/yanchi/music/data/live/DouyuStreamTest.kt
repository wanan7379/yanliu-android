package com.yanchi.music.data.live

import com.yanchi.music.data.source.douyu.DouyuStream
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 斗鱼 `auth` 现算与 `multirates` 解析。
 *
 * 向量是**算法定义的固定快照**（不是站点签发的一次性值）：
 * 公式已在 2026-12-30 用真实站点验证过 —— 按它算出的 `auth` 打 `getH5PlayV1` 回
 * `error=0 / msg=ok` 并给出真 FLV 地址。这里锁住的是「实现别再改动公式」。
 */
class DouyuStreamTest {

    @Test
    fun `auth 单次迭代`() {
        assertEquals(
            "5e0e059f2c6fd5f7dba4c0ba6fee8af9",
            DouyuStream.auth("randstr0", "key0123456789", 1, 0, "123456", 1700000000L),
        )
    }

    @Test
    fun `auth enc_time 是迭代次数`() {
        assertEquals(
            "891fe50c20e12a22e10bc54f6fe6f30f",
            DouyuStream.auth("randstr0", "key0123456789", 2, 0, "123456", 1700000000L),
        )
    }

    @Test
    fun `auth is_special 为 1 时不拼房间号和时间`() {
        assertEquals(
            "b1469a0dc183af02a889606b13ddaa82",
            DouyuStream.auth("randstr0", "key0123456789", 1, 1, "123456", 1700000000L),
        )
    }

    @Test
    fun `auth 真实站点取值组合`() {
        // key / rand_str / enc_time 取自 2026-12-30 真实 getEncryption 回包，ts 是那一轮的请求时间
        assertEquals(
            "518da6a0b027b8445d145e7e72606f5c",
            DouyuStream.auth(
                "ZTrGwn3jn5rxusYh",
                "5S2vl0fMXsO94cWbtL78221113",
                1,
                0,
                "2561707",
                1798583010L,
            ),
        )
    }

    @Test
    fun `enc_time 给 0 也至少迭代一次`() {
        // 服务端理论上不会给 0，但真给了也不能算成「一次都不迭代」的另一个公式
        assertEquals(
            DouyuStream.auth("randstr0", "key0123456789", 1, 0, "123456", 1700000000L),
            DouyuStream.auth("randstr0", "key0123456789", 0, 0, "123456", 1700000000L),
        )
    }

    @Test
    fun `newDid 是 32 位小写 hex`() {
        val d = DouyuStream.newDid()
        assertEquals(32, d.length)
        assertTrue("含非 hex 字符：$d", d.all { it in '0'..'9' || it in 'a'..'f' })
        assertTrue("两次生成不应相同", d != DouyuStream.newDid())
    }

    @Test
    fun `multirates 解析成档位表`() {
        val data = com.yanchi.music.core.json.AppJson
            .parseToJsonElement(
                """{"rtmp_url":"https://hw3.douyucdn2.cn/live","rate":0,
                   "multirates":[{"name":"原画","rate":0},{"name":"高清","rate":2},{"name":"","rate":3}]}""",
            ) as JsonObject
        val q = DouyuStream.qualitiesOf(data)
        assertEquals(3, q.size)
        assertEquals("0", q[0].key)
        assertEquals("原画", q[0].label)
        assertEquals("2", q[1].key)
        assertEquals("高清", q[1].label)
        // 名字空着时不能留空标签，界面那排 chip 会变成一个空按钮
        assertEquals("档位3", q[2].label)
    }

    @Test
    fun `multirates 缺失时档位表为空`() {
        val data = com.yanchi.music.core.json.AppJson
            .parseToJsonElement("""{"rtmp_url":"https://hw3.douyucdn2.cn/live"}""") as JsonObject
        assertTrue(DouyuStream.qualitiesOf(data).isEmpty())
    }
}
