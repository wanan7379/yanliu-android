package com.yanchi.music.data.model

/**
 * 取流失败的四种真实原因。
 *
 * 之前所有失败都收敛成一句「在所有源都不可用」，用户没法知道是没登录、没会员、
 * 还是网络不通——只能反复点同一首。这里分开记，界面才说得清。
 */
enum class ResolveFailReason {
    /** 该源有账号体系，且本机没有登录态 */
    NEED_LOGIN,

    /** 登录了，但接口明确不给（付费/VIP/无版权） */
    NEED_VIP,

    /** 连接或读超时 */
    TIMEOUT,

    /** DNS 解析失败、连接被重置、502 这类 */
    NETWORK,

    /** 请求成功但没有可播地址 */
    EMPTY,

    /** 其它（解析异常、字段变了） */
    UNKNOWN;

    /** 界面上怎么称呼它 */
    val label: String
        get() = when (this) {
            NEED_LOGIN -> "需要登录"
            NEED_VIP -> "需要会员"
            TIMEOUT -> "超时"
            NETWORK -> "网络不通"
            EMPTY -> "没有可用地址"
            UNKNOWN -> "解析失败"
        }
}

data class ResolveFailure(
    val sourceId: String,
    val sourceName: String,
    val reason: ResolveFailReason,
)
