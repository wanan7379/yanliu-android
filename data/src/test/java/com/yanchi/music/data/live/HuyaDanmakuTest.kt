package com.yanchi.music.data.live

import com.yanchi.music.data.source.huya.HuyaDanmaku
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 虎牙 WS 帧解析。
 *
 * 两份样本都是 2026-12-30 在宿主 Chrome 里 CDP 抓 `Network.webSocketFrameReceived` 的原始
 * `payloadData`（房间 11342412，主播 uid 1394575534），**没有改一个字节**。
 */
class HuyaDanmakuTest {

    /** 651 字节，三条弹幕：星星爱啵啵 / 丰哥 / 猫脸逗逗 */
    private val frame651 =
        "00161d0001027d060f6c6976653a313339343537353533341900020a011f461d0000050200032f58" +
            "231d5f892f81cc10000b0a011aec1d0001023f02531f88ae1106732900030a026a76cf2d160fe698" +
            "9fe6989fe788b1e595b5e595b5266168747470733a2f2f68757961696d672e6d737374617469632e" +
            "636f6d2f6176617461722f313034382f35612f333333326365633165396431393036323732613735" +
            "6432336363613861645f3138305f3133352e6a70673f31373530343634383539300140135900020a" +
            "00021d000024026a76cf2d12531f88ae201032000087924c5c6c7c8c9600acba06001c200236000b" +
            "ccdc0b0a000b1d00000200010b0b0a03000001174a3a04e31606e4b8b0e593a5266168747470733a" +
            "2f2f68757961696d672e6d737374617469632e636f6d2f6176617461722f313032342f61632f6437" +
            "643534613462633735303766663661386565636635333866643161315f3138305f3133352e6a7067" +
            "3f313632383635333131343002400e5900010a000b1d0000010c0b0b0a030000011748ccdc39160c" +
            "e78cabe884b8e98097e98097266168747470733a2f2f68757961696d672e6d737374617469632e63" +
            "6f6d2f6176617461722f313035312f37342f63326235666233333236326132666533633232343330" +
            "31343335626230655f3138305f3133352e6a70673f313632343834313434303003400e5900020a00" +
            "021d000026030000011748ccdc3912531f88ae200831074a4c5c6c7c8c9600acba06001c20023600" +
            "0bccdc0b0a000b1d00000200010b0b3900030a00031d00000c000810022c30014c5c6c70230b0a00" +
            "011d00000c000810022c30014c5c6c70230b0a00051d0000080606e6989fe9a5ad0b231d5f892fb1" +
            "5d6c000b2c36004c5c6600"

    /** 182 字节，一条弹幕：学则对古城（这条没带头像，用来证明不能靠头像确认正文） */
    private val frame182 =
        "00161d000100a8060f6c6976653a313339343537353533341900010a0117df1d0001008103000001" +
            "1751b85510160fe5ada6e58899e5afb9e58fa4e59f8e2c350000000000000000460052531f88ae6a" +
            "090c190c2a00ff10042c30ff40ff50ff0b3a00ff10042c30014c5a0c1c20ff306440ff5064660070" +
            "ff80ff0b690c7c80ff0b490c5c690c7a0c1c26003c46005c6a0c1c0b760086009c0b890c0b76008a" +
            "0c1d000c0b231d5f893364dcf8000b2c36004c5c6600"

    private fun hex(s: String) = ByteArray(s.length / 2) {
        ((s[it * 2].digitToInt(16) shl 4) or s[it * 2 + 1].digitToInt(16)).toByte()
    }

    @Test
    fun `帧公式 总长等于长度字段加十四`() {
        val a = hex(frame651)
        val b = hex(frame182)
        assertEquals(651, a.size)
        assertEquals(182, b.size)
        // 长度字段在 5..6（大端），加 7 字节头 + 7 字节尾正好是整帧
        assertEquals(a.size, (((a[5].toInt() and 0xff) shl 8) or (a[6].toInt() and 0xff)) + 14)
        assertEquals(b.size, (((b[5].toInt() and 0xff) shl 8) or (b[6].toInt() and 0xff)) + 14)
    }

    @Test
    fun `三条弹幕的正文都能解出来`() {
        val got = HuyaDanmaku.parse(hex(frame651)).map { it.text }
        assertEquals(listOf("星星爱啵啵", "丰哥", "猫脸逗逗"), got)
    }

    @Test
    fun `没有头像的那条照样能解`() {
        val got = HuyaDanmaku.parse(hex(frame182)).map { it.text }
        assertEquals(listOf("学则对古城"), got)
    }

    @Test
    fun `频道标识不会被当成人话`() {
        // live:1394575534 也是 0x16 开头的 STR，必须排掉
        val got = HuyaDanmaku.parse(hex(frame182)).map { it.text }
        assertTrue(got.none { it.startsWith("live:") })
    }

    @Test
    fun `不是这套帧的心跳包返回空而不是崩`() {
        // 格式 A 的 Tars UniPacket（心跳/响应走同一根连接），带 4 字节小端总长
        val beat = hex("bd02000023d00000c8003032000042000000")
        assertTrue(HuyaDanmaku.parse(beat).isEmpty())
        assertTrue(HuyaDanmaku.parse(ByteArray(0)).isEmpty())
        assertTrue(HuyaDanmaku.parse(ByteArray(9)).isEmpty())
    }

    private fun ByteArray.hx() = joinToString("") { "%02x".format(it) }

    /** 2026-12-30 宿主实连成功时发出去的订阅帧，长度字段必须是 0x19 */
    @Test
    fun `订阅 live 十位 uid 的帧与实测逐字节一致`() {
        assertEquals(
            "00101d00001b0900010600" + "6c6976653a31333436363039373135" + "2c36004c5c6600",
            HuyaDanmaku.subscribe("live:1346609715").hx(),
        )
    }

    @Test
    fun `订阅帧长度字段等于十二加频道字节数`() {
        val f = HuyaDanmaku.subscribe("live:0")
        assertEquals(12 + "live:0".toByteArray().size, f[5].toInt() and 0xff)
        assertEquals("live:0", String(f, 11, 6, Charsets.UTF_8))
        assertEquals(6 + 5 + 6 + 7, f.size)
    }

    @Test
    fun `launch 帧是实测那 117 字节`() {
        val f = HuyaDanmaku.hex(
            "00031d0000680000006810032c3c40ff56066c61756e6368660877734c61756e63687d000043080001060474526571" +
                "1d0000360a0c16002615776562683526302e312e3026776562736f636b6574360c48555941265a4826323035" +
                "324a060016002600360046000b0b8c980ca80c2c36004c5c6600",
        )
        assertEquals(117, f.size)
        assertTrue(f.copyOfRange(0, 3).contentEquals(byteArrayOf(0x00, 0x03, 0x1d)))
        assertTrue(String(f, Charsets.ISO_8859_1).contains("webh5&0.1.0&websocket"))
    }
}
