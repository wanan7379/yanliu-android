package com.yanchi.music.data.source.douyin

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 抖音签名 SDK 自检的判定分支（纯 JVM）。
 *
 * 输入是页面里实测到的值，探针出处见 [DySelfCheck] 注释：宿主机 Chromium 138（与 App 内系统 WebView
 * 同引擎）2026-12-28 实测 `www.douyin.com` 三个页面，`byted_acrawler` 的成员里**没有 `sign`**，
 * 签名入口是 `frontierSign`（返回 `{"X-Bogus":"…"}`，16 字符）。
 *
 * 为什么要单测这几行：它决定用户看到的是「去看内核」还是「重开 App」——
 * 这两种病在 0.22.x 一直被我揉成一句「签名 URL 没截到」，用户照着做也没用。
 * 0.22.12 之前的版本更糟：它只认 `.sign`，而站点删了那个 API，于是**永远报 NoSdk**（假阳性）。
 */
class DySignVerdictTest {

    /** 抖音现状：没有 sign，只有 frontierSign，且实算出了签名 */
    @Test
    fun 只有frontierSign且能算_Ready() {
        assertEquals(DySignVerdict.Ready, verdictOf("object", "undefined", "function", true, true))
    }

    /** 老 API 万一回来了、且能算，也算通 —— 不写死必须用哪一个入口 */
    @Test
    fun 老sign回来了也能算_Ready() {
        assertEquals(DySignVerdict.Ready, verdictOf("object", "function", "undefined", true, true))
    }

    /** 打包方式改版可能让它变成 function，一样算「在」 */
    @Test
    fun 打成function也算挂上() {
        assertEquals(DySignVerdict.Ready, verdictOf("function", "undefined", "function", true, true))
    }

    @Test
    fun SDK完全不存在_NoSdk() {
        assertEquals(DySignVerdict.NoSdk, verdictOf("undefined", "undefined", "undefined", false, false))
    }

    /** SDK 对象在，但两个签名入口都没有 —— 挂了一半，别判成「根本没挂」 */
    @Test
    fun SDK在但没有任何签名入口_NoApi() {
        assertEquals(DySignVerdict.NoApi, verdictOf("object", "undefined", "undefined", false, false))
    }

    /** 入口是函数，但实算抛错（JSVMP 中途断了）—— 同样是挂了一半 */
    @Test
    fun 入口在但实算失败_NoApi() {
        assertEquals(DySignVerdict.NoApi, verdictOf("object", "undefined", "function", false, true))
    }

    /** SDK 齐了、能算，但 cookie 里没有 __ac_signature：首页那次自动 reload 没走完 / cookie 被清 */
    @Test
    fun 能算却没算出签名_NoSignature() {
        assertEquals(DySignVerdict.NoSignature, verdictOf("object", "undefined", "function", true, false))
    }

    /** cookie 在但 SDK 没了（被导航走、被清）—— SDK 优先判，因为那是不可能自愈的那一头 */
    @Test
    fun cookie在但SDK没了仍判NoSdk() {
        assertEquals(DySignVerdict.NoSdk, verdictOf("undefined", "undefined", "undefined", false, true))
    }
}
