package com.yanchi.music.core.network

import com.yanchi.music.core.log.YLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * CDN 节点先用一小段 Range 探一下再决定用哪个。
 *
 * 起因：B 站 dash 会顺手给一串 backupUrl，里面混着 `xxx.edge.mountaintoys.cn:4483`
 * 这种死节点。以前"先拿第一个直接播"，撞上死节点就只能对着黑屏干等 9 秒兜底计时器，
 * 再切下一个 —— 用户看到的就是"这条视频等了好久"。
 *
 * 现在改成：并发对每个候选发 `Range: bytes=0-1`，谁先回 200/206 就用谁，
 * 全部超时（默认 1.2 秒）就退回第一个候选，交给播放页的老兜底逻辑。
 * 探测是并发的，正常情况下只多花几十到两三百毫秒，比干等 9 秒便宜得多。
 */
object NodeProbe {

    // client 挪到 Http.probeClient（0.17.3 收口）：探活也是 HTTP，不该在这儿留第三份 client 配置

    /**
     * @return 首个能通的候选地址；一个都不通时返回 null（调用方自己回退到第一个）。
     */
    suspend fun firstLive(
        candidates: List<String>,
        headers: Map<String, String> = emptyMap(),
        budgetMs: Long = 900L,
    ): String? {
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return if (alive(candidates[0], headers)) candidates[0] else null
        val started = System.currentTimeMillis()
        // 注意：不能让探测挂住开播。以前用 coroutineScope 里 launch + withTimeout，
        // 超时后 coroutineScope 仍要等那些阻塞的 OkHttp 调用返回，实测拖到 3.5–5s 才继续；
        // 这里用一个独立 scope，超时立刻返回，剩下的探测在后台自生自灭。
        val probeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val first = CompletableDeferred<String>()
        candidates.forEach { url ->
            probeScope.launch {
                if (alive(url, headers)) first.complete(url)
            }
        }
        val winner = withTimeoutOrNull(budgetMs) { first.await() }
        probeScope.cancel()
        val cost = System.currentTimeMillis() - started
        val host = winner?.let { runCatching { java.net.URI(it).host }.getOrNull() }
        YLog.i("video", "节点探测 ${candidates.size} 路 -> ${host ?: "全不通，退回第一路"} (${cost}ms)")
        return winner
    }

    /** 只取头 2 字节，够了：能回 200/206 就说明这个 host 活着且不需要登录态。 */
    private suspend fun alive(url: String, headers: Map<String, String>): Boolean = try {
        Http.newCallWith(Http.probeClient, url, headers + ("Range" to "bytes=0-1")).execute().use { resp ->
            resp.code == 200 || resp.code == 206
        }
    } catch (e: Throwable) {
        false
    }
}
