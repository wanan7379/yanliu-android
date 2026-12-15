package com.yanchi.music.core.source

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 搜索/列表层失败的最小分类。
 *
 * 取流那边已经有 ResolveFailReason 了，问题在更前面：`src.search()` 一直用
 * `runCatching{}.getOrElse{ emptyList() }` 把「HTTP 403」「-462 风控」「JSON 结构变了」
 * 和「真的没搜到」压成同一个空列表，界面只能说「所有源都请求失败了」。
 *
 * 这里只做一件事：让失败带着原因往上走。为了不破坏老调用方（很多地方 catch IOException），
 * SourceFail 继承 IOException —— 老代码照旧能 catch，新代码能读 kind。
 */
enum class FailKind {
    /** 该源有账号体系，本机没登录 / 登录过期 */
    Login,

    /** 超时、连不上、被风控、5xx */
    Network,

    /** 登录了但接口明确不给（付费/VIP/无版权） */
    Paid,

    /** 接口路径或字段变了，解析不出来 */
    Schema,

    /** 请求成功，但确实什么都没有 */
    Empty,
    ;

    val label: String
        get() = when (this) {
            Login -> "需要登录"
            Network -> "网络/风控"
            Paid -> "需要会员"
            Schema -> "接口没给"
            Empty -> "没有结果"
        }
}

class SourceFail(
    val kind: FailKind,
    val detail: String,
    cause: Throwable? = null,
) : IOException(detail, cause) {
    /** 是源自己抛出来的分类失败（不是底层偶然崩的异常） */
    val isFromSource: Boolean get() = true
}

/**
 * 把各种失败归一成 SourceFail。规则都是实测出来能对上的，不做「大概是」判断：
 * 401/403 当登录；412/418/429 与 5xx 当风控/网络；404/410 当接口没了；
 * 解析异常当结构变了。剩下的才落到 UNKNOWN（按网络算）。
 */
object Fails {

    /**
     * 包住一次「请求 + 解析」，把任何异常换成带 kind 的 SourceFail 再往上抛。
     * 这是给 31 个源统一用的入口：以前每个源都写 `runCatching{}.getOrElse{ emptyList() }`，
     * 失败被吞成「0 条」，界面只能说「所有源都请求失败了」。
     *
     * @param fallback 认不出异常类型时按哪一类算（纯解析场景传 Schema）
     */
    inline fun <T> guard(fallback: FailKind = FailKind.Network, block: () -> T): T =
        try {
            block()
        } catch (e: SourceFail) {
            throw e
        } catch (e: Throwable) {
            throw of(e, fallback)
        }

    fun http(sourceId: String, code: Int, body: String = ""): SourceFail {
        val head = body.take(100).replace('\n', ' ')
        return when (code) {
            401, 403 -> SourceFail(FailKind.Login, "HTTP $code · $sourceId 要登录", null)
            404, 410 -> SourceFail(FailKind.Schema, "HTTP $code · 接口路径可能变了", null)
            412, 418, 429 -> SourceFail(FailKind.Network, "HTTP $code · 被风控", null)
            in 500..599 -> SourceFail(FailKind.Network, "HTTP $code · 服务端出错", null)
            else -> SourceFail(FailKind.Network, "HTTP $code${if (head.isEmpty()) "" else " · $head"}", null)
        }
    }

    fun login(sourceId: String, why: String): SourceFail =
        SourceFail(FailKind.Login, "$sourceId $why", null)

    fun network(why: String): SourceFail = SourceFail(FailKind.Network, why, null)

    fun schema(why: String, cause: Throwable? = null): SourceFail =
        SourceFail(FailKind.Schema, why, cause)

    fun paid(sourceId: String, why: String): SourceFail =
        SourceFail(FailKind.Paid, "$sourceId $why", null)

    /** 已经是 SourceFail 就原样返回；否则按异常类型/文案猜一次，猜不出来按网络算 */
    fun of(err: Throwable?, fallback: FailKind = FailKind.Network): SourceFail {
        if (err is SourceFail) return err
        val root = generateSequence(err) { it.cause }.lastOrNull() ?: err
        return when {
            root is SocketTimeoutException -> network("连接超时")
            root is UnknownHostException -> network("域名解析失败")
            root is ConnectException -> network("连不上")
            root is kotlinx.serialization.SerializationException ->
                schema("JSON 结构和预期不一样", root)
            root is org.json.JSONException -> schema("JSON 解析失败", root)
            // kotlinx.serialization 的「这个字段不是 JsonArray」会抛 IllegalArgumentException/IllegalStateException，
            // 它不是序列化异常，但性质一样：接口结构变了
            root is IllegalArgumentException && (root.message ?: "").contains("is not a Json") ->
                schema("结构不对：${root.message?.take(60)}", root)
            root is IllegalStateException && (root.message ?: "").contains("is not a Json") ->
                schema("结构不对：${root.message?.take(60)}", root)
            else -> {
                val msg = (root?.message ?: "").lowercase()
                when {
                    msg.contains("timeout") -> network("超时")
                    msg.contains("failed to connect") -> network("连不上")
                    Regex("""http (5\d\d)""").find(msg) != null -> network(root?.message ?: "5xx")
                    Regex("""http (40[13])""").find(msg) != null -> login("-", "要登录")
                    Regex("""http (404|410)""").find(msg) != null -> schema(root?.message ?: "接口 404")
                    msg.contains("-462") -> network("网易云风控 -462")
                    else -> SourceFail(fallback, root?.message?.take(80) ?: "未知失败", err)
                }
            }
        }
    }
}
