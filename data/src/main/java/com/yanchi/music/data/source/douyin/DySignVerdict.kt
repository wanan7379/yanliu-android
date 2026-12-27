package com.yanchi.music.data.source.douyin

/**
 * 抖音签名 SDK 自检的判定结果。**故意从 [DySelfCheck] 里拆出来**：
 * 那一侧要引 `android.webkit.WebView`，纯 JVM 单测碰不得；判定本身是纯函数，抽出来就能钉死。
 *
 * 0.22.12 改口径：原来只认 `byted_acrawler.sign`，而**抖音网页版早就没有这个方法了**。
 * 宿主机 Chromium 138（与 App 内系统 WebView 同引擎）实测 `www.douyin.com` 首页 / `jingxuan` / `discover`
 * 三个页面，`Object.keys(window.byted_acrawler)` 稳定是这十个：
 *
 * ```
 * frontierSign, getReferer, init, isWebmssdk, report,
 * setConfig, setTTWebid, setTTWebidV2, setTTWid, setUserMode
 * ```
 *
 * 里面**没有 `sign`**（`typeof .sign === "undefined"`），签名入口叫 [frontier]，
 * 返回 `{"X-Bogus":"…"}`（16 字符，老 X-Bogus，不是 202~214 字符的 a_bogus）。
 * 也就是说：拿 `.sign` 当「SDK 好没好」的标尺，**任何时候都不可能通过** —— 这条指标本身是错的，
 * 不是环境有问题（真机 WebView 内核 138.0.7204.179 与宿主机一致，SDK 加载完全正常）。
 *
 * 而 a_bogus 也没有任何公开 API 能算：`window.bdms` 实测只有 Object.prototype 上的东西，
 * `sign` / `getABogus` / `aBogus` 全 undefined；真算法在 JSVMP（`_$webrt_*`）字节码里，不对外。
 * → 所以 App 的 a_bogus **只能靠页面自己发出请求再截 URL**（`DyPage` 那条路），这条路线本来就是对的。
 */
internal enum class DySignVerdict {
    /** 还没查过 */
    Unknown,

    /** SDK 挂上、有签名入口、入口真能算出签名、`__ac_signature` cookie 也在 —— 签名这条路通 */
    Ready,

    /** `byted_acrawler` 不存在（`undefined`）：脚本压根没到页面，或页面还没加载完 */
    NoSdk,

    /**
     * SDK 对象在，但**签名入口不可用**：既没有 `frontierSign` 也没有老 `sign`，
     * 或者 `frontierSign` 是函数却试算出不来东西（JSVMP 字节码跑到一半断了）。
     * 这是「挂了一半」，和「完全没挂」的处置不一样：前者重开 App 通常就好，后者要看内核。
     */
    NoApi,

    /** 入口在、能算，但 cookie 里没有 `__ac_signature`：首页那次自动 reload 没走完，或 cookie 被清 */
    NoSignature,
}

/**
 * 五条输入 → 一个判定。输入都来自页面实测（探针见 `DySelfCheck`）：
 *
 * - `ac` = `typeof window.byted_acrawler`
 * - `sign` = `typeof window.byted_acrawler.sign` —— **正常值就是 `undefined`**，抖音已经没有它了
 * - `frontier` = `typeof window.byted_acrawler.frontierSign` —— 这才是现在的签名入口
 * - `signWorks` = 拿 `frontierSign` 实算一次，有没有真出签名字符串（证明 JSVMP 跑通了）
 * - `hasSig` = cookie 里有没有 `__ac_signature`
 *
 * 注意 `ac` 既可能是 `object` 也可能是 `function`（打包方式改版就会变），两个都算「在」。
 * `sign` 与 `frontier` **任一**是函数就算有入口 —— 不写死「必须有 sign」，也不写死「必须有 frontier」，
 * 站点以后再把入口改名，只要还有一个能出签名，判定就不会误报。
 */
internal fun verdictOf(
    ac: String,
    sign: String,
    frontier: String,
    signWorks: Boolean,
    hasSig: Boolean,
): DySignVerdict = when {
    ac != "object" && ac != "function" -> DySignVerdict.NoSdk
    sign != "function" && frontier != "function" -> DySignVerdict.NoApi
    !signWorks -> DySignVerdict.NoApi
    !hasSig -> DySignVerdict.NoSignature
    else -> DySignVerdict.Ready
}
