package com.yanchi.music.data.source.douyin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

/**
 * 抖音直播弹幕的 protobuf 解帧：只解界面要画的两个字段，不引 protobuf 依赖。
 *
 * 三层包法（字段号来自 Webcast 的公开 .proto）：
 * ```
 * PushFrame: 1 seqId 2 logId 3 service 4 method 5 headers 6 payloadEncoding
 *            7 payloadType 8 payload(bytes)
 * Response:  1 messages 2 cursor 3 fetchInterval 4 now 5 internalExt
 *            8 heartbeatDuration 9 needAck
 * Message:   1 method(string) 2 payload(bytes) 3 msgId 4 msgType
 * WebcastChatMessage: 2 user 3 content(string)
 * User:      1 id 2 shortId 3 nickname(string)
 * ```
 *
 * `payloadEncoding == "gzip"` 先解压再当 Response 解。解析失败一律回 null：
 * 弹幕是锦上添花，坏一帧不能把连接搞崩。
 */
internal object DouyinProto {

    /** 一条聊天弹幕 */
    data class Chat(val text: String, val user: String)

    data class Message(val method: String, val payload: ByteArray)

    data class Response(
        val messages: List<Message>,
        val internalExt: String,
        val needAck: Boolean,
        val heartbeatMs: Long,
    )

    /** PushFrame 拆出来的载荷；[encoding] 为空或 gzip */
    data class Frame(val payload: ByteArray, val encoding: String)

    fun frame(buf: ByteArray): Frame? {
        var encoding = ""
        var payload: ByteArray? = null
        Reader(buf).walk { no, _, bytes ->
            when (no) {
                6 -> encoding = bytes?.toString(Charsets.UTF_8).orEmpty()
                8 -> payload = bytes
            }
        }
        val p = payload ?: return null
        return Frame(p, encoding)
    }

    /** PushFrame.payload → Response。`gzip` 解不开就回 null，不抛 */
    fun response(frame: Frame): Response? {
        val raw = if (frame.encoding.equals("gzip", true)) {
            gunzip(frame.payload) ?: return null
        } else {
            frame.payload
        }
        val messages = ArrayList<Message>(8)
        var ext = ""
        var needAck = false
        var beat = 0L
        Reader(raw).walk { no, v, bytes ->
            when (no) {
                1 -> bytes?.let { b -> message(b)?.let { messages += it } }
                5 -> ext = bytes?.toString(Charsets.UTF_8).orEmpty()
                8 -> beat = v
                9 -> needAck = v != 0L
            }
        }
        return Response(messages, ext, needAck, beat)
    }

    private fun message(buf: ByteArray): Message? {
        var method = ""
        var payload: ByteArray? = null
        Reader(buf).walk { no, _, bytes ->
            when (no) {
                1 -> method = bytes?.toString(Charsets.UTF_8).orEmpty()
                2 -> payload = bytes
            }
        }
        val p = payload ?: return null
        return Message(method, p)
    }

    /** 一条 `WebcastChatMessage` → 正文 + 昵称。正文空就丢（进场、点赞不走这条 method） */
    fun chat(buf: ByteArray): Chat? {
        var text = ""
        var user = ""
        Reader(buf).walk { no, _, bytes ->
            when (no) {
                2 -> bytes?.let { user = nickname(it) }
                3 -> text = bytes?.toString(Charsets.UTF_8).orEmpty()
            }
        }
        if (text.isBlank()) return null
        return Chat(text, user)
    }

    private fun nickname(userBuf: ByteArray): String {
        var name = ""
        Reader(userBuf).walk { no, _, bytes ->
            if (no == 3) name = bytes?.toString(Charsets.UTF_8).orEmpty()
        }
        return name
    }

    /**
     * ack 帧：把 [internalExt] 塞进 `Response` 的字段 5，再包成 `payloadType="ack"` 的 PushFrame。
     * **不回这一帧服务端三秒左右就断**，和「连不上」看起来一样，别误判成网络问题。
     */
    fun ack(logId: Long, internalExt: String): ByteArray {
        val resp = Writer().bytes(5, internalExt.toByteArray(Charsets.UTF_8)).done()
        return Writer()
            .varint(2, logId)
            .string(7, "ack")
            .bytes(8, resp)
            .done()
    }

    /** 心跳帧：`payloadType="hb"`，空 payload */
    fun heartbeat(logId: Long): ByteArray =
        Writer().varint(2, logId).string(7, "hb").done()

    private fun gunzip(buf: ByteArray): ByteArray? = runCatching {
        GZIPInputStream(ByteArrayInputStream(buf)).use { it.readBytes() }
    }.getOrNull()

    // ---------- 读 ----------

    /**
     * 顺序读 protobuf：`each(字段号, varint 值, length-delimited 内容)`。
     * 不认识或类型不对的字段直接跳过（站点加字段是常态），解坏就结束这一帧，不抛。
     */
    private class Reader(private val b: ByteArray) {
        private var p = 0

        fun walk(each: (Int, Long, ByteArray?) -> Unit) {
            while (p < b.size) {
                val tag = varint() ?: return
                val no = (tag shr 3).toInt()
                when (tag and 7L) {
                    0L -> {
                        val v = varint() ?: return
                        each(no, v, null)
                    }
                    2L -> {
                        val bytes = bytes() ?: return
                        each(no, 0L, bytes)
                    }
                    1L -> if (!skipFixed(8)) return
                    5L -> if (!skipFixed(4)) return
                    else -> return
                }
            }
        }

        private fun varint(): Long? {
            var shift = 0
            var v = 0L
            while (p < b.size) {
                val c = b[p].toInt() and 0xFF
                p++
                v = v or ((c and 0x7F).toLong() shl shift)
                if (c and 0x80 == 0) return v
                shift += 7
                if (shift > 63) return null
            }
            return null
        }

        private fun bytes(): ByteArray? {
            val len = varint() ?: return null
            val start = p
            val end = start + len.toInt()
            if (len < 0 || end < start || end > b.size) return null
            p = end
            return b.copyOfRange(start, end)
        }

        private fun skipFixed(n: Int): Boolean {
            if (p + n > b.size) return false
            p += n
            return true
        }
    }

    // ---------- 写 ----------

    private class Writer {
        private val out = ByteArrayOutputStream(64)

        fun varint(no: Int, v: Long) = apply {
            tag(no, 0)
            writeVarint(v)
        }

        fun string(no: Int, s: String) = bytes(no, s.toByteArray(Charsets.UTF_8))

        fun bytes(no: Int, b: ByteArray) = apply {
            tag(no, 2)
            writeVarint(b.size.toLong())
            out.write(b)
        }

        fun done(): ByteArray = out.toByteArray()

        private fun tag(no: Int, wt: Int) = writeVarint((no.toLong() shl 3) or wt.toLong())

        private fun writeVarint(v: Long) {
            var x = v
            while (true) {
                val c = (x and 0x7F).toInt()
                x = x ushr 7
                if (x == 0L) {
                    out.write(c)
                    return
                }
                out.write(c or 0x80)
            }
        }
    }
}
