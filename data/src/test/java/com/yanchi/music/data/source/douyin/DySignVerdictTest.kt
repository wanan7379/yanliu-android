package com.yanchi.music.data.source.douyin

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 抖音签名 SDK 自检的判定分支（纯 JVM）。
 *
 * 输入是页面里实测到的三个值，探针出处见 [DySelfCheck] 注释里那段抖音首页内联脚本原文：
 * `window.byted_acrawler.init(...)` / `byted_acrawler.sign("", __ac_nonce)` / `_f3("__ac_signature", ...)`。
 *
 * 为什么要单测这几行：它决定用户看到的是「去看内核」还是「重开 App」——
 * 这两种病在 0.22.x 一直被我揉成一句「签名 URL 没截到」，用户照着做也没用。
 */
class DySignVerdictTest {

    @Test
    fun SDK挂上且算出签名_Ready() {
        assertEquals(DySignVerdict.Ready, verdictOf("object", "function", true))
    }

    /** 打包方式改版可能让它变成 function，一样算「在」 */
    @Test
    fun 打成function也算挂上() {
        assertEquals(DySignVerdict.Ready, verdictOf("function", "function", true))
    }

    @Test
    fun SDK完全不存在_NoSdk() {
        assertEquals(DySignVerdict.NoSdk, verdictOf("undefined", "undefined", false))
    }

    /** 脚本加载了但没初始化完：acrawler 在，sign 还不是函数 —— 和「完全没在」同一类病，都别去查 cookie */
    @Test
    fun SDK在但sign不是函数_NoSdk() {
        assertEquals(DySignVerdict.NoSdk, verdictOf("object", "undefined", false))
    }

    /** SDK 齐了但 cookie 里没有 __ac_signature：首页那次自动 reload 没走完 / cookie 被清 */
    @Test
    fun SDK在却没算出签名_NoSignature() {
        assertEquals(DySignVerdict.NoSignature, verdictOf("object", "function", false))
    }

    /** cookie 在但 SDK 没了（被导航走、被清）—— SDK 优先判，因为那是不可能自愈的那一头 */
    @Test
    fun cookie在但SDK没了仍判NoSdk() {
        assertEquals(DySignVerdict.NoSdk, verdictOf("undefined", "undefined", true))
    }
}
