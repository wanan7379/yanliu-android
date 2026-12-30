package com.yanchi.music.data.source.douyu

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.data.model.LivePlay
import com.yanchi.music.data.model.LiveQuality
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody

/**
 * 斗鱼取流（`getH5PlayV1`）需要的**加密流**：key 下发 + `auth` 现算。
 *
 * ## 为什么不能像虎牙那样直接要地址
 * 斗鱼 PC/H5 播放器从 2024 年起把请求体整体换成了 `enc_data`（base64 的一段 JSON，
 * 里面带着本次 `key` / `rand_str` / `expire_at` / 服务端 `sign` / 调用方 `did`/`ip`/`ua`），
 * 再配一个 `auth` 校验。缺 `auth` 就走 `403`（正文是「鉴权失败」三个字，不是网页错误页）。
 *
 * ## 算法来源（2026-12-30 从站点自己的 `web-encrypt` 包里读出来的，不是猜的）
 * ```
 * sign({type:'stream', ts, rid}):
 *   o = is_special==1 ? "" : rid + ts
 *   a = key                        // 顶层 key，不是 cpp 里的
 *   h = rand_str
 *   repeat(enc_time) { h = md5(h + a) }
 *   auth = md5(h + a + o)
 * ```
 * 其中 `key` / `rand_str` / `enc_time` / `is_special` / `enc_data` 全部来自
 * `wgapi/livenc/liveweb/websec/getEncryption?did=`，`enc_time` 实测为 1（迭代次数由服务端给，
 * 所以按字段循环，不写死）。
 *
 * ## 已验证
 * - 2026-12-30 用纯 HTTP（无浏览器、无 Cookie、随机 32 位 `did`）实打：
 *   `getEncryption` `error=0` → 按上式算 `auth` → `getH5PlayV1` 回 `error=0 / msg=ok`，
 *   `rtmp_url=https://hw3.douyucdn2.cn/live`，`rtmp_live=2561707rnbHyNki4.flv?wsAuth=…&token=…`。
 * - 同一份 body 在浏览器页面上下文里也回 `error=0`，两条路径结果一致 → **不依赖登录态、不依赖 Cookie**，
 *   App 里 OkHttp 直接能跑，不需要借 WebView。
 *
 * ## 踩过的坑（别再试）
 * - `lapi/live/getH5Play/<rid>`（**无 V1**）：一律 `403 鉴权失败`，已废弃。
 * - 只带 `{cdn, rate, iar, ive, donor, tt}` 打 V1：回 HTML 错误页，因为缺 `enc_data`/`auth`。
 * - `betard/<rid>` 的 `video_links` 是「推荐视频」列表、`room.live_url` 是 `false`，都不是直链。
 */
internal object DouyuStream {

    /** key 下发：`did` 随便给一个 32 位 hex 即可，返回的 `enc_data` 会把这个 did 绑进去 */
    private const val KEY_API = "https://www.douyu.com/wgapi/livenc/liveweb/websec/getEncryption?did="

    /** 取流。`<rid>` 是房间号 */
    private const val PLAY_API = "https://www.douyu.com/lapi/live/getH5PlayV1/"

    /**
     * 桌面 Chrome UA。实测移动 UA 也能过，但 `enc_data` 里的 `op.ua` 会跟着变；
     * 固定桌面 UA 是为了让日志里的 ua 与站点播放器一致，便于对账。
     */
    const val UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36"

    /** `ver`：站点播放器写死的客户端版本标识，换别的值服务端会降档 */
    private const val VER = "Douyu_new"

    /** key 提前 60s 过期：`expire_at` 是秒级，卡边界容易刚好过期 */
    private const val EXPIRE_GUARD_MS = 60_000L

    /** 一份下发的 key。`cpp` 下那两把是弹幕/心跳用的，取流不需要，一起留着给弹幕那头用 */
    data class Keys(
        val did: String,
        val key: String,
        val randStr: String,
        val encTime: Int,
        val isSpecial: Int,
        val encData: String,
        /** 秒级 */
        val expireAt: Long,
        val danmuKey: String = "",
        val heartbeatKey: String = "",
    )

    private var cached: Keys? = null

    fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * 现算 `auth`。纯函数，单测直接打这个。
     * [encTime] 是迭代次数（服务端下发），[isSpecial] 为 1 时 `o` 为空串。
     */
    fun auth(
        randStr: String,
        key: String,
        encTime: Int,
        isSpecial: Int,
        rid: String,
        ts: Long,
    ): String {
        val o = if (isSpecial == 1) "" else rid + ts
        var h = randStr
        repeat(encTime.coerceAtLeast(1)) { h = md5(h + key) }
        return md5(h + key + o)
    }

    /** 32 位 hex 的 did。站点只要一个稳定标识，不要求真机身份 */
    fun newDid(): String {
        val hex = "0123456789abcdef"
        return (1..32).map { hex[Random.nextInt(16)] }.joinToString("")
    }

    private fun JsonObject.str(name: String): String = (this[name] as? JsonPrimitive)?.content.orEmpty()

    /**
     * 拿 key（带缓存）。失败返回 null 并打日志 —— 上层回落到网页，
     * 不把「key 接口挂了」说成「这个房间没开播」。
     */
    suspend fun keys(tag: String, force: Boolean = false): Keys? {
        val now = System.currentTimeMillis()
        cached?.let { if (!force && it.expireAt * 1000L - EXPIRE_GUARD_MS > now) return it }
        val did = cached?.did ?: newDid()
        val text = runCatching {
            Http.call(
                KEY_API + did,
                mapOf(
                    "User-Agent" to UA,
                    "Accept" to "application/json, text/plain, */*",
                    "Referer" to "https://www.douyu.com/",
                ),
            ) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(tag, "取流 key 请求失败 ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val root = runCatching { AppJson.parseToJsonElement(text) as JsonObject }.getOrNull()
            ?: run {
                YLog.w(tag, "取流 key 回包不是 JSON：${text.take(120)}")
                return null
            }
        val data = root["data"] as? JsonObject ?: run {
            YLog.w(tag, "取流 key 无 data（error=${root.str("error")} msg=${root.str("msg")}）")
            return null
        }
        val key = data.str("key")
        val randStr = data.str("rand_str")
        val encData = data.str("enc_data")
        if (key.isBlank() || randStr.isBlank() || encData.isBlank()) {
            YLog.w(
                tag,
                "取流 key 字段缺（key=${key.take(6)} rand=${randStr.take(6)} enc=${encData.length}）",
            )
            return null
        }
        val cpp = data["cpp"] as? JsonObject
        val k = Keys(
            did = did,
            key = key,
            randStr = randStr,
            encTime = data.str("enc_time").toIntOrNull() ?: 1,
            isSpecial = data.str("is_special").toIntOrNull() ?: 0,
            encData = encData,
            expireAt = data.str("expire_at").toLongOrNull() ?: 0L,
            danmuKey = (cpp?.get("danmu") as? JsonObject)?.str("key").orEmpty(),
            heartbeatKey = (cpp?.get("heartbeat") as? JsonObject)?.str("key").orEmpty(),
        )
        cached = k
        YLog.i(
            tag,
            "取流 key 就绪 did=${did.take(8)}… enc_time=${k.encTime} special=${k.isSpecial} 有效至 ${k.expireAt}",
        )
        return k
    }

    /**
     * 要一个能播的地址。
     *
     * [rate] 传 `-1` = 让服务端挑默认档；切档就传 `multirates` 里那个 `rate` 值。
     *
     * 实测返回：`rtmp_url` 是**主机前缀**（`https://hw3.douyucdn2.cn/live`），
     * `rtmp_live` 是**文件名 + 一整串 query**，两段拼起来才是完整地址。
     * `error=0` 但 `rtmp_live` 为空 = 房间没开播。
     */
    suspend fun playUrl(tag: String, roomId: String, rate: Int = -1): LivePlay? {
        if (roomId.isBlank()) return null
        val ks = keys(tag) ?: return null
        val ts = System.currentTimeMillis() / 1000
        val auth = auth(ks.randStr, ks.key, ks.encTime, ks.isSpecial, roomId, ts)
        val form = FormBody.Builder()
            .add("enc_data", ks.encData)
            .add("tt", ts.toString())
            .add("did", ks.did)
            .add("auth", auth)
            .add("cdn", "")
            .add("ver", VER)
            .add("rate", rate.toString())
            .add("hevc", "0") // 明确要 H.264：FLV 里的 H.265 media3 解不了
            .add("fa", "0")
            .add("ive", "0")
            .build()
        val text = runCatching {
            Http.call(
                PLAY_API + roomId,
                mapOf(
                    "User-Agent" to UA,
                    "Accept" to "application/json, text/plain, */*",
                    "Referer" to "https://www.douyu.com/$roomId",
                    "Origin" to "https://www.douyu.com",
                    "Content-Type" to "application/x-www-form-urlencoded",
                ),
                body = form,
            ) { it.body?.string().orEmpty() }
        }.getOrElse { e ->
            YLog.w(tag, "取流请求失败 room=$roomId ${e.javaClass.simpleName} ${e.message}")
            return null
        }
        val root = runCatching { AppJson.parseToJsonElement(text) as JsonObject }.getOrNull()
            ?: run {
                // 缺 auth / key 过期时服务端回 HTML 错误页，不是 JSON
                YLog.w(tag, "取流回包不是 JSON room=$roomId：${text.take(120).replace("\n", " ")}")
                return null
            }
        val error = root.str("error")
        if (error != "0") {
            YLog.w(tag, "取流被拒 room=$roomId error=$error msg=${root.str("msg")}")
            return null
        }
        val data = root["data"] as? JsonObject ?: return null
        val host = data.str("rtmp_url").trimEnd('/')
        val live = data.str("rtmp_live")
        if (live.isBlank()) {
            YLog.i(tag, "取流 room=$roomId 没有流地址（未开播/轮播房）")
            return null
        }
        // 少数回包给的是相对前缀（`/live`），补齐主机
        val url = if (host.isBlank() || !host.startsWith("http")) {
            "https://hw3.douyucdn2.cn/live/$live"
        } else {
            "$host/$live"
        }
        val isHls = url.contains(".m3u8")
        val rates = qualitiesOf(data)
        val current = data.str("rate").toIntOrNull() ?: rate
        YLog.i(
            tag,
            "取流 room=$roomId -> ${if (isHls) "hls" else "flv"} cdn=${data.str("rtmp_cdn")} " +
                "rate=$current 档位 ${rates.joinToString { it.label }}",
        )
        return LivePlay(
            url = url,
            format = if (isHls) "hls" else "flv",
            quality = rates.firstOrNull { it.key == current.toString() }?.label.orEmpty(),
            qualities = rates,
            line = data.str("rtmp_cdn").ifBlank { "douyu" },
            headers = mapOf(
                "Referer" to "https://www.douyu.com/$roomId",
                "User-Agent" to UA,
            ),
        )
    }

    /** `multirates` → 档位表。`rate` 就是切档时要回传的值，`name` 是「原画/高清/流畅」 */
    internal fun qualitiesOf(data: JsonObject): List<LiveQuality> =
        (data["multirates"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val r = o.str("rate").toIntOrNull() ?: return@mapNotNull null
            val name = o.str("name").ifBlank { "档位$r" }
            LiveQuality(key = r.toString(), label = name)
        }
}
