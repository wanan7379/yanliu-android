package com.yanchi.music.data.source.douyin

/**
 * 抖音签名 SDK 自检的判定结果。**故意从 [DySelfCheck] 里拆出来**：
 * 那一侧要引 `android.webkit.WebView`，纯 JVM 单测碰不得；判定本身是纯函数，抽出来就能钉死。
 */
internal enum class DySignVerdict {
    /** 还没查过 */
    Unknown,

    /** SDK 挂上、sign 是函数、`__ac_signature` cookie 也在 —— 签名这条路通 */
    Ready,

    /** `byted_acrawler` 不存在，或存在但没有 `sign`（脚本加载了没初始化也是这条） */
    NoSdk,

    /** SDK 在、sign 也在，但 cookie 里没有 `__ac_signature`：首页那次自动刷新没走完，或 cookie 被清 */
    NoSignature,
}

/**
 * 三条输入 → 一个判定。输入都来自页面实测（见 [DySelfCheck] 的注释，探针是抖音首页内联脚本原文）：
 *
 * - `ac` = `typeof window.byted_acrawler`
 * - `sign` = `typeof window.byted_acrawler.sign`
 * - `hasSig` = cookie 里有没有 `__ac_signature`
 *
 * 注意 `ac` 既可能是 `object` 也可能是 `function`（打包方式改版就会变），两个都算「在」。
 */
internal fun verdictOf(ac: String, sign: String, hasSig: Boolean): DySignVerdict = when {
    ac != "object" && ac != "function" -> DySignVerdict.NoSdk
    sign != "function" -> DySignVerdict.NoSdk
    !hasSig -> DySignVerdict.NoSignature
    else -> DySignVerdict.Ready
}
