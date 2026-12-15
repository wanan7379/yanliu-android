package com.yanchi.music.core.json

import kotlinx.serialization.json.Json

/**
 * 全工程唯一的 Json 实例。
 *
 * 以前 data/source/ 下 27 个源 + 发现页/热词/CoverResolver/QuarkClient 各自 `private val json = Json{...}`，
 * 配置还分三档（有的 isLenient、有的不），同一个响应在两个源里可能一个能解析、一个崩。
 * 这里统一成「读别人的响应」这一种用法：忽略未知字段 + 宽松模式。
 * 如果要写自己的 JSON（请求体拼装），另开实例，别把这个改严。
 */
val AppJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}
