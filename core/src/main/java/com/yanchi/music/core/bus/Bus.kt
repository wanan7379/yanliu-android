package com.yanchi.music.core.bus

import android.os.Handler
import android.os.Looper
import com.yanchi.music.core.log.YLog

/**
 * 砚迟总线：单进程、同步、有序、无 broker。
 *
 * 只做三件事：订阅、转发、留一份 retained 给后到的订阅者。
 * 不做 QoS 分级、不做通配符、不做跨进程、不序列化 —— 那些是给网络准备的，这里用不上。
 *
 * 派发一律主线程：调用方如果在 IO 线程 publish，这里切回主线程再回调，
 * 免得 UI 状态在后台线程被写。
 */
object Bus {

    private class Entry(
        val topic: String,
        val handler: (Msg) -> Unit,
    )

    private val lock = Any()
    private val entries = mutableListOf<Entry>()
    private val retained = mutableMapOf<String, Msg>()
    private val ring = ArrayDeque<Msg>()
    private val main = Handler(Looper.getMainLooper())
    private var seq = 0L

    /** 最近 200 条，调试面板用。只留摘要，不留整对象。 */
    fun log(): List<Msg> = synchronized(lock) { ring.toList() }

    fun subscriberCount(topic: String): Int =
        synchronized(lock) { entries.count { it.topic == topic } }

    fun retainedOf(topic: String): Msg? = synchronized(lock) { retained[topic] }

    fun subscribe(topic: String, handler: (Msg) -> Unit): BusSubscription =
        subscribeAll(listOf(topic), handler)

    fun subscribeAll(topics: List<String>, handler: (Msg) -> Unit): BusSubscription {
        val list = topics.map { Entry(it, handler) }
        synchronized(lock) { entries += list }
        // 后到的人先补 retained（只补配置类 topic，位置类不 retained）
        topics.forEach { t -> retainedOf(t)?.let(handler) }
        return BusSubscription {
            synchronized(lock) { entries.removeAll(list) }
        }
    }

    /**
     * @param retain true 只给「配置/最后一份语义」的 topic 用。位置这种高频更新的
     * 一旦 retained，新页面一进来就会收到过期位置并 seek 回去（清单 9.2）。
     */
    fun publish(topic: String, payload: BusPayload, retain: Boolean = false, from: String = "") {
        val msg = synchronized(lock) {
            val m = Msg(topic, payload, ++seq, System.currentTimeMillis(), from)
            ring.addLast(m)
            while (ring.size > 200) ring.removeFirst()
            if (retain) retained[topic] = m
            m
        }
        val targets = synchronized(lock) { entries.filter { it.topic == topic }.toList() }
        if (topic != Topic.PLAYER_STATE) {
            YLog.i("bus", "$topic <- ${payload::class.simpleName}（${targets.size} 个订阅者）")
        }
        if (targets.isEmpty()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            targets.forEach { it.handler(msg) }
        } else {
            main.post { targets.forEach { it.handler(msg) } }
        }
    }

    /** 测试/调试用：清空订阅与日志，不影响 retained。 */
    fun reset() {
        synchronized(lock) { entries.clear(); ring.clear(); seq = 0L }
    }
}
