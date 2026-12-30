package com.yanchi.music.data.source.douyin

import com.yanchi.music.data.source.douyin.sign.AbCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * `a_bogus` 对照台：拿**真实样本**验「表 + 解码链」这套骨架。
 *
 * 为什么做成需要环境变量才跑：真签名只能从现签页面截（[com.yanchi.music.data.source.douyin.DyPage]），
 * 而这个仓库里没有、也不该有真实样本（它带着账号时间戳）。拿到样本后这样跑：
 *
 * ```
 * AB_S4=<64 字符的 s4 表> AB_SAMPLE=<192 字符的 a_bogus> \
 *   ./gradlew :data:testDebugUnitTest --tests "*AbOracleTest*"
 * ```
 *
 * 通过说明三件事：样本字符集与 s4 表一致、能解码、解码后的长度满足 4 字节分组
 * （也就是 garble 的输入口径对得上）。**通过不等于签名能复算**——payload 的字段排列还缺，
 * 这一步只是把「表」这个唯一可外部验证的环节先锁住。
 */
class AbOracleTest {

    @Test
    fun `真实样本能用 s4 表解码且落进 garble 的分组`() {
        val table = System.getenv("AB_S4").orEmpty()
        val sample = System.getenv("AB_SAMPLE").orEmpty()
        Assume.assumeTrue(
            "没有真实样本，跳过（设 AB_S4 与 AB_SAMPLE 后再跑）",
            table.length == 64 && sample.isNotBlank(),
        )

        val outside = sample.filter { it !in table }
        assertTrue("样本里有 s4 表外的字符：$outside（表抄错了或样本不是 s4 编码）", outside.isEmpty())

        val raw = AbCrypto.base64Decode(sample, table)
        assertNotNull("按 s4 表解不出来", raw)
        assertTrue("解出来是空的", raw!!.isNotEmpty())
        assertEquals(
            "解码后 ${raw.size} 字节不是 4 的倍数，说明 s4 表或 padding 口径不对",
            0,
            raw.size % 4,
        )

        // 能走到这里说明整条「表 → 字节 → garble 分组」的链路是通的；
        // 再往后（RC4 解出的 payload 字段）需要字段排列，属于下一刀。
        val restored = AbCrypto.ungarble3to4(raw)
        assertEquals(raw.size / 4 * 3, restored.size)
    }
}
