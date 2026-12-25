package com.yanchi.music.data.source.bilibili

import com.yanchi.music.core.crypto.WbiSign

/**
 * B 站 wbi 签名 —— 实现在 `core/crypto/WbiSign.kt`。
 *
 * 这里只剩一层转发：声明式配置的 `sign.kind = "wbi"` 走的是同一份代码，
 * 两份拷贝会漂移，而签名漂移的症状只是「0 条 / 412」，查起来很费劲。
 */
internal object Wbi {

    /** 取（或复用）mixinKey；nav 免登录也有 key */
    suspend fun key(headers: Map<String, String>): String? = WbiSign.key(headers)

    /** 给参数补 `wts` / `w_rid`，返回完整 query */
    fun sign(params: Map<String, String>, key: String?): String = WbiSign.signQuery(params, key)

    /** 拼 URL：参数已在 [sign] 里编码过，这里只拼前缀 */
    fun url(path: String, signedQuery: String): String = "https://api.bilibili.com$path?$signedQuery"
}
