package com.yanchi.music.data.source.decl

import com.yanchi.music.core.crypto.MiguCrypto
import com.yanchi.music.core.log.YLog

/**
 * 站点特异的**整包编解码**：响应体解密、请求体加密。
 *
 * ## 为什么要有注册表，而不是 `when (kind) { "migu" -> … }`
 *
 * 这类算法天生「一个站一套」：咪咕滚动异或、网易云 eapi 的 AES-128-ECB、下一家可能又是别的。
 * 写成 `when` 分支，等于每加一个站就改一次框架，还得跟着发版；而它们又都属于**源自己的知识**，
 * 不该长在框架里。所以框架只留一个接口 + 一张表，具体算法**由源/插件注册进来**。
 *
 * ## 边界（定死，别越界）
 *
 * - **原语留在原生**：`md5` / `sha1` / `sha256`、hex、base64 这类通用计算继续走
 *   [Signs] 与 `MessageDigest`，不需要注册，也不需要跑 JS —— 它们没有站点知识。
 * - **站点算法一律从这张表走**：本站的换位表、盐、加密模式都是站点知识，注册进来。
 * - **明文必须原样放行**：`decode` 对没加密的响应要返回入参本身（幂等），
 *   这样源里写一次 `decode` 就不用按接口区分（见 [com.yanchi.music.data.source.decl.SourceConfig.decode]）。
 *
 * ## 以后怎么写新的
 *
 * 实现 [Codec] 再 [register] 一次即可；`name` 就是配置里 `"decode"` / `"encode"` 填的字符串。
 * 用 JS 写也可以（本站算出来的算法天然是 JS），只要拿 [JsCodec] 包一层注册，名字一样能用 ——
 * 具体实现等第一个真需要 JS 的源出现再写，不做没有用例的空壳。
 */
interface Codec {

    /** 配置里点名用的名字，小写比较 */
    val name: String

    /**
     * 响应体 → 明文。**没加密时必须原样返回入参**（用 `===` 判断需不需要换包）。
     *
     * @param header 取响应头（有些站把签名放 `signature` 头里，而不是塞进 body）
     */
    fun decode(bytes: ByteArray, header: (String) -> String?): ByteArray

    /**
     * 请求体 → 服务端要的样子；返回 null 表示「这个 codec 不管请求体」。
     *
     * 接在 `body` / `bodyJson` 填完之后、发出去之前，拿到的是**最终字节**，
     * 所以整包加密（把 JSON 变成 `params=<十六进制>`）和逐字节变换都能表达。
     */
    fun encode(body: ByteArray): ByteArray? = null
}

/**
 * 编解码注册表。**唯一入口**，框架别处不许再写 `when (名字)`。
 */
object Codecs {

    private const val LOG = "codec"

    private val byName = java.util.concurrent.ConcurrentHashMap<String, Codec>()

    /** 注册一个 codec；同名覆盖（外置源可以替换内置实现） */
    fun register(codec: Codec) {
        byName[codec.name.lowercase()] = codec
        YLog.i(LOG, "注册编解码 ${codec.name}")
    }

    /** 按名字取；null / 空 / `none` 一律当「不处理」 */
    fun get(name: String?): Codec? {
        val n = name?.trim()?.lowercase() ?: return null
        if (n.isEmpty() || n == "none") return null
        return byName[n]
    }

    /** 已注册的名字，报错时列出来，省得去翻代码 */
    fun names(): List<String> = byName.keys.sorted()

    init {
        // 内置项：咪咕滚动异或。它是目前唯一在用的 decode，语义与 0.18.x 手写时一致
        register(MiguCodec)
    }
}

/** 咪咕：`AB CD 01` 开头或 `signature: 1` 头的滚动异或，算法见 [MiguCrypto] */
internal object MiguCodec : Codec {
    override val name: String get() = "migu"

    override fun decode(bytes: ByteArray, header: (String) -> String?): ByteArray =
        MiguCrypto.decode(bytes, header("signature"))

    // 咪咕只加密响应，请求体是明文表单
    override fun encode(body: ByteArray): ByteArray? = null
}
