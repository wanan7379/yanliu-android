package com.yanchi.music.core.auth

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 登录态的压缩与还原。
 *
 * 为什么需要：一份登录态其实很肥——31 个源的 Cookie 加上抖音那一堆 localStorage
 * （bd_ticket_guard_pubKey / x_tt_token / s_v_web_id / 三份 sid_guard），
 * 导出的 JSON 到过 2.6 MB。而**剪贴板是一次 Binder 事务**，上限 1 MB 且文本按 UTF-16 算，
 * 直接 `setPrimaryClip(2.6MB)` 必然抛 `TransactionTooLargeException` 把 App 打死
 * （用户这轮就是点「复制全部登录态」闪退，日志里躺着 `data parcel size 2625744 bytes`）。
 *
 * 两条路一起走：
 *  1) 能先把冗余砍掉就砍——同名 Cookie 只留一条（见 [CookieStore.put]），抖音那一份
 *     16670 字符直接降到 8487。
 *  2) 还超就 gzip + base64 压一层，带 [PREFIX] 前缀。粘贴回来时 [AuthPort.importText]
 *     见到前缀自己解压，用户不用管压缩包里是什么。
 *
 * 只压不加密：里面本来就是 Cookie，加密只会让「贴给谁都得先有钥匙」，反而更容易丢。
 */
object AuthPacker {

    /** 压缩串的前缀。认这个前缀才动手解压，避免把普通 Cookie 原文误当 base64 */
    const val PREFIX = "YZ1:"

    /**
     * 剪贴板能安全承受的字符数。
     *
     * Binder 事务上限 1 MB，ClipData 里的文本按 UTF-16 走（1 字符 ≈ 2 字节），
     * 再留一半余量给事务里的其它字段，所以定 200_000 字符 ≈ 400 KB。
     */
    const val CLIP_LIMIT = 200_000

    fun pack(text: String): String {
        val buf = ByteArrayOutputStream()
        GZIPOutputStream(buf).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return PREFIX + Base64.getEncoder().encodeToString(buf.toByteArray())
    }

    /** 还原。认不出（前缀不对 / base64 坏了 / 不是 gzip）就 null，交给调用方去试别的格式 */
    fun unpack(packed: String): String? {
        val body = packed.trim()
            .removePrefix(PREFIX)
            .filterNot { it.isWhitespace() }
        if (body.length < 16) return null
        return runCatching {
            val raw = Base64.getDecoder().decode(body)
            GZIPInputStream(raw.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun isPacked(text: String): Boolean = text.trim().startsWith(PREFIX)

    /**
     * 给剪贴板用的形态：放得下就原样给（人能看能改），放不下就压一层。
     * 不在这里做「放弃复制」，因为压完还超的那一档要由界面引导去导出文件。
     */
    fun forClipboard(text: String): String =
        if (text.length <= CLIP_LIMIT) text else pack(text)

    /** 压缩后能省多少：给日志和 Toast 报个数，别让用户对着「复制成功」猜 */
    fun ratio(before: Int, after: Int): String =
        if (before <= 0) "0%" else "${after * 100 / before}%（${before} -> ${after} 字符）"
}
