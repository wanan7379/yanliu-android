package com.yanchi.music.core.bridge

/**
 * 分片收集器：不管分片从哪条通道来都往里喂，齐了回调一次。
 *
 * 两条通道：
 * 1. `@JavascriptInterface` 桥（`window.__vgNative.chunk`）—— 首选，走 WebView 自己的
 *    Java↔JS 通道，页面对 console 的劫持碰不到它，也不会「单条消息太长被截」。
 * 2. `console.log`（`JSB|` + `JS|`）—— 兜底，桥被页面摘掉时用。
 *
 * 不用本地 TCP/WebSocket：WebView 继承系统代理，页面的 `fetch('http://127.0.0.1:xxx')`
 * 会被代理走，还要处理和代理/指纹浏览器抢端口。
 *
 * 两条通道线程不同（桥在 JavaBridge 线程，console 在主线程），所以这里全程 `synchronized`，
 * 回调由调用方保证切回主线程。
 */
class ChunkSink(private val onDone: (String) -> Unit) {

    private var want = 0
    private val parts = LinkedHashMap<Int, String>()
    private var fired = false

    /** 收到「总片数」声明（`JSB|n`）。0 或负数当没声明 */
    @Synchronized
    fun declare(total: Int) {
        if (fired) return
        want = total.coerceAtLeast(0)
    }

    /**
     * 收到一片。越界序号、总片数对不上、已完成过一律丢，不拼半截。
     * 页面自己的 `console.log` 混进来时就是靠这里挡住的。
     */
    @Synchronized
    fun accept(seq: Int, total: Int, payload: String) {
        if (fired) return
        if (want <= 0) want = total.coerceAtLeast(0)
        if (want <= 0) return
        if (seq !in 0 until want || total != want) return
        parts[seq] = payload
        if (JsChunks.complete(want, parts)) {
            val joined = JsChunks.join(want, parts) ?: return
            fired = true
            onDone(joined)
        }
    }

    /** 新一轮注入前清空：旧分片不能污染新结果 */
    @Synchronized
    fun reset() {
        want = 0
        parts.clear()
        fired = false
    }

    @Synchronized
    fun received(): Int = parts.size

    @Synchronized
    fun expected(): Int = want

    @Synchronized
    fun indices(): List<Int> = parts.keys.sorted()

    @Synchronized
    fun isFinished(): Boolean = fired
}
