package com.yanchi.music.data.source.decl

import java.security.MessageDigest

/**
 * 请求签名，声明式版本。
 *
 * 只表达「怎么把参数拼成一串、再取什么摘要」这一层，正好覆盖
 * 「参数排序拼接 + 盐 + md5」这一大家族（千千、bodian、酷狗的一部分）。
 *
 * 它**故意不做**的事：跑站点自己的 JS、碰设备指纹、读 Cookie。
 * 那些不是「拼串取摘要」能表达的，硬塞进来只会变成一个假装通用的空壳。
 */
data class SignSpec(
    /**
     * 白名单式「整套签名算法」，有值就**不看**下面那些拼串字段。
     *
     * 目前只认 `"wbi"`（B 站）：它要先去 `nav` 取 key、再按 64 项换位表得到 mixinKey，
     * 产出的是**整条 query**（含 `wts` / `w_rid`）而不是单个参数值 —— 拼串模型表达不了。
     * 和 `decode: "migu"` 一个思路：算法自包含，配置只写一行点名。
     */
    val kind: String? = null,
    /** 结果放回哪个 query 参数，默认 `sign` */
    val param: String = "sign",
    /** `md5` / `sha1` / `sha256` */
    val algo: String = "md5",
    /**
     * 参与摘要的原文模板，认三个占位：
     * - `${params}`       按配置书写顺序拼 `k=v&k=v`
     * - `${paramsSorted}` 按 key 排序后拼（千千就是这个）
     * - `${path}`         请求路径，如 `/v1/search`
     */
    val input: String = "\${paramsSorted}",
    val salt: String = "",
    /** 盐拼在原文**前面**（bodian 的 `kuwotest` 就是前缀） */
    val saltFirst: Boolean = false,
    /** 摘要前把原文里的非字母数字全部去掉：`"alnum"` */
    val strip: String? = null,
    /**
     * 摘要前把原文**按字符**排序（不是按参数名）。
     *
     * 波点就是这个怪规则：`query` 里所有字母数字抽出来排成一串，参数顺序反而无所谓。
     * 只有它这么干，所以单独开一个开关，不去污染 `${paramsSorted}` 的语义。
     */
    val charSort: Boolean = false,
    val upper: Boolean = false,
    /** 签名前先补进参数表的项，值可以是模板（`${nowSec}` 之类） */
    val add: Map<String, String> = emptyMap(),
    /** 自检向量。**必填**，见 [Signs.problem] 的说明 */
    val selfTest: SignTest? = null,
)

/**
 * 自检向量：拿一组固定参数算一遍，和 [expect] 比对。
 *
 * 存在的理由很实在——签名算错**不会报错**。接口会回 200，只是里面 0 条，或者干脆 403。
 * 这种 bug 混在热更新的配置里，表现和「这个源挂了」一模一样，能查一晚上。
 * 所以装载时先算一遍：对不上就不装这条源，日志里直接说清楚期望值和实算值。
 */
data class SignTest(
    val params: Map<String, String>,
    val expect: String,
    val path: String = "/",
)

object Signs {

    private const val PARAMS = "\${params}"
    private const val SORTED = "\${paramsSorted}"
    private const val PATH = "\${path}"

    /** 按 [spec] 算出签名值。[params] 是**已填好模板**的参数表，不含签名参数本身。 */
    fun digest(spec: SignSpec, params: Map<String, String>, path: String): String {
        // strip / charSort 只作用在**参数串**上，不作用在模板的其余部分。
        // 波点就是这规矩：参数抽成字母数字再排序，而路径原样拼在后面（它的斜杠不能被吃掉）。
        fun prep(joined: String): String {
            var s = joined
            if (spec.strip == "alnum") s = s.filter { it.isLetterOrDigit() }
            if (spec.charSort) s = s.toCharArray().sorted().joinToString("")
            return s
        }
        val input = spec.input
            .replace(PARAMS, prep(params.entries.joinToString("&") { "${it.key}=${it.value}" }))
            .replace(SORTED, prep(params.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }))
            .replace(PATH, path)
        val raw = if (spec.saltFirst) spec.salt + input else input + spec.salt
        val hex = hash(spec.algo, raw)
        return if (spec.upper) hex.uppercase() else hex
    }

    /** 自检：通过返回 null，不通过返回一句人话（直接进日志 / 装载失败原因）。 */
    fun problem(spec: SignSpec): String? {
        // 白名单算法给不出「离线期望值」：wbi 的 wts 是秒级时间戳，query 每次都不同，
        // 配置里写死一个 expect 只会在换秒后必错。它的正确性由固定向量单测覆盖
        // （WbiSign.SELF_TEST_RAW → SELF_TEST_MIXIN + 一个固定 wts 的 w_rid）。
        if (spec.kind != null) return null
        val t = spec.selfTest ?: return "缺 selfTest 自检向量（签名算错不会报错，装载前必须先验一遍）"
        val got = digest(spec, t.params, t.path)
        if (!got.equals(t.expect, ignoreCase = true)) {
            return "自检不通过：期望 ${t.expect}，实算 $got（input=${spec.input} algo=${spec.algo}）"
        }
        return null
    }

    private fun hash(algo: String, s: String): String {
        val name = when (algo.lowercase()) {
            "md5" -> "MD5"
            "sha1" -> "SHA-1"
            "sha256" -> "SHA-256"
            else -> error("不认识的签名算法：$algo（只有 md5/sha1/sha256）")
        }
        return MessageDigest.getInstance(name).digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
