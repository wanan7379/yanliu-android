package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.network.SessionCookies
import com.yanchi.music.core.source.Fails
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.RequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 取流层：从「这首 + 偏好音质」到一条能播的直链。
 *
 * 六条路，按配置走哪条由 `stream` 段决定：
 * - `live`：直播地址是固定模板，没有节目接口；
 * - `prepare`：先问一句（歌曲宝的 `play_id`），拿到值才能拼下一句；
 * - `flow`：多步带状态的流程（夸克转存六步），中间值靠步骤名进 ctx；
 * - `direct`：不发请求，直接按模板拼；
 * - `follow`：不要 JSON，要 302 跳出去之后的那个地址；
 * - `tiers`：一档一档往下试，取到直链就停。
 *
 * 每一条最后都要过三件事：探活（`probe`）、播放头（`playHeaders`/`playHeadersOff`）、
 * 真实音质（`qualityBy`/`qualityFromUrl`）——「接口说无损」不算，得看响应和后缀。
 */
internal class DeclStream(
    private val cfg: SourceConfig,
    private val id: String,
    private val vars: DeclVars,
    private val net: DeclNet,
) {

    private val log: String get() = "decl/$id"

    suspend fun resolve(song: Song, preferred: Quality): StreamInfo? {
        val s = cfg.stream ?: return null
        vars.ensure()
        val seed = vars.vars() + vars.songVars(song)

        // 直播：界面造的 `live:<频率 id>`，地址是固定模板，没有节目接口可查
        s.live?.let { live ->
            if (song.extra.startsWith(live.prefix)) {
                val url = fill(live.url, seed)
                YLog.i(log, "$id 直播 ${song.extra} -> $url")
                return StreamInfo(
                    url = url,
                    quality = live.quality,
                    sizeBytes = 0L,
                    format = live.format,
                    headers = live.headers.ifEmpty { s.playHeaders },
                )
            }
        }
        // 前置请求（歌曲宝：详情页里才有 play_id），失败就当这首歌取不到
        val prep = if (s.prepare == null) emptyMap() else {
            runCatching { runStep(s.prepare, seed) }.getOrElse { e ->
                YLog.w(log, "$id 前置请求失败（${song.title}）：${e.message}")
                return null
            }
        }
        val base = seed + prep

        // 0) flow：多步带状态的流程（夸克转存六步）。中间值靠步骤名进 ctx，最后一步给直链
        if (s.flow.isNotEmpty()) {
            // 流程里任何一步失败都当「这首取不到」：最常见的是没登录网盘（401 require login），
            // 抛到播放器会变成红色故障条，其实只是要用户去内容源登录一下
            val (direct, _) = runCatching { runFlow(s.flow, base, s.urlPath, s.headers) }
                .getOrElse { e ->
                    YLog.w(log, "$id 取流流程中断（${song.title}）：${e.message}")
                    return null
                }
            if (direct.isBlank() || !direct.startsWith("http")) {
                YLog.w(log, "$id 流程走完没拿到直链：${direct.take(60)}")
                return null
            }
            YLog.i(log, "$id 流程直链 ${song.title} -> ${direct.take(80)}…")
            val fmt = if (s.formatFromUrl) formatOf(direct, s.format) else s.format
            return StreamInfo(
                url = direct,
                quality = if (s.qualityFromUrl) qualityOfUrl(direct, s.quality) else s.quality,
                sizeBytes = 0L,
                format = fmt,
                headers = playHeadersOf(s.playHeaders, s.playHeadersOff, direct, base),
            )
        }

        // 1) direct：不发请求，直接按模板拼（直链可由 id 与固定路径拼出的源属于这类）
        s.direct?.let { tpl ->
            val url = fill(tpl, base)
            val hs = s.headers.mapValues { (_, v) -> fill(v, base) }
            // 真探活：地址能不能连，连不上就当这个源没有；不然播放器会拿到一条死链自己转圈
            if (s.probe && !alive(url, hs, s.raw)) {
                YLog.w(log, "$id 直链探活失败：${url.take(80)}")
                return null
            }
            return StreamInfo(
                url = url,
                quality = s.quality,
                sizeBytes = 0L,
                format = if (s.formatFromUrl) formatOf(url, s.format) else s.format,
                headers = hs,
            )
        }

        val tpl = s.url ?: throw Fails.schema("$id 的 stream 既没有 direct 也没有 url")

        // 2) tiers / 单档：一档一档往下试
        val tiers = s.tiers.ifEmpty { listOf(Tier(emptyMap(), s.quality, s.format)) }

        for (tier in orderedTiers(tiers, preferred, s.tryAllTiers)) {
            val tierVals = tier.params.mapValues { (_, v) -> fill(v, base) }
            // 某个档的参数是空的，就别发这次请求：酷狗没有 SQ 哈希时 request 里 hash= 空，
            // 打过去只会拿一个 error，白等一次超时
            val missing = tierVals.filterValues { it.isBlank() }.keys
            if (missing.isNotEmpty()) {
                YLog.i(log, "$id 跳过 ${tier.quality} 档：${missing.joinToString(",")} 为空")
                continue
            }
            val combined = base + tierVals
            // 档位自带的键如果 `stream.params` 里没声明，只放进 ctx 是不会出现在 query 上的
            // （`callRaw` 只遍历 `params` 的键）。酷狗的 hash 本来就在 params 里，所以以前没暴露；
            // 咪咕的 resourceType / toneFlag 只在档位上，漏了就会收到「must not be blank」。
            val tierParams = s.params + tierVals.filterKeys { it !in s.params }

            // 3) follow：这个源不发 JSON，它回 302；要的是跳出去之后的那个地址（煎饼搜 api.php）
            if (s.follow) {
                val resp = runCatching {
                    // 带 Range：跟着 302 过去以后别把整首歌拉下来，只要头两个字节
                    net.callRaw(
                        tpl, s.method, tierParams, s.headers + ("Range" to "bytes=0-1"),
                        s.raw, combined, s.sign, s.body, s.contentType,
                        withCookie = s.cookie,
                    )
                }.getOrElse { e ->
                    YLog.w(log, "$id 取流跳转失败，降一档：${e.message}")
                    null
                } ?: continue
                val end = resp.url.replace("http://", "https://")
                if (s.followNotHost != null && end.contains(s.followNotHost, ignoreCase = true)) {
                    YLog.w(log, "$id 没跳出 ${s.followNotHost}（HTTP ${resp.code}）：${end.take(80)}")
                    continue
                }
                if (!end.startsWith("http")) continue
                YLog.i(log, "$id 直链 ${song.title} -> ${end.take(80)}…")
                return StreamInfo(
                    url = end,
                    quality = tier.quality,
                    sizeBytes = 0L,
                    format = if (s.formatFromUrl) formatOf(end, s.format) else s.format,
                    headers = playHeadersOf(s.playHeaders, s.playHeadersOff, end, base),
                )
            }

            val body = runCatching {
                net.call(
                    tpl, s.method, tierParams, s.headers, s.raw, combined, probe = s.probe, sign = s.sign,
                    body = s.body, contentType = s.contentType, withCookie = s.cookie,
                )
            }
                .getOrElse { e ->
                    YLog.w(log, "$id 取流 ${tier.params} 失败，降一档：${e.message}")
                    null
                } ?: continue

            val url = when {
                s.match.isNotEmpty() -> {
                    // 多段就要每一段都命中：少一段拼出来的是残缺地址，宁可当失败
                    val parts = s.match.map { pat ->
                        runCatching { Regex(pat, RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.getOrNull(1) }
                            .getOrNull()?.takeIf { it.isNotBlank() }
                    }
                    if (parts.any { it == null }) null else parts.joinToString(s.join)
                }
                s.urlPaths.isNotEmpty() -> {
                    val root = runCatching { AppJson.parseToJsonElement(body) }.getOrNull()
                    s.urlPaths.firstNotNullOfOrNull { path ->
                        root?.let { JsonPath.text(it, path) }?.takeIf { it.isNotBlank() }
                    }
                }
                (tier.urlPath ?: s.urlPath) != null -> runCatching {
                    JsonPath.text(AppJson.parseToJsonElement(body), tier.urlPath ?: s.urlPath!!)
                }.getOrNull()
                else -> null
            }

            var finalUrl = url
            s.replace.forEach { (from, to) -> finalUrl = finalUrl?.replace(from, to) }
            if (finalUrl.isNullOrBlank() || !finalUrl.startsWith("http")) {
                // 以前这里直接 continue，静默降档：接口改了、解密没生效、路径写错，
                // 表现都是「取流全 null 且一条日志都没有」，只能靠猜。留一句，带上前 120 字符的响应。
                YLog.w(log, "$id 第 ${tier.quality} 档没取到直链（urlPath=${tier.urlPath ?: s.urlPath}）：${body.take(120)}")
                continue
            }

            val playHs = playHeadersOf(s.playHeaders, s.playHeadersOff, finalUrl, base)
            // POST 端点发 `Range: bytes=0-0` 是错语义（它会真的建资源/扣配额），只对 GET 探活
            if (s.probe && s.method == "GET" && !alive(finalUrl, playHs, s.raw)) {
                YLog.w(log, "$id 第 ${tier.quality} 档直链探活失败，降一档：${finalUrl.take(80)}")
                continue
            }

            // 响应里的元数据：酷狗同一首可能只回 128k，硬标无损就是骗自己的进度条
            val resp = runCatching { AppJson.parseToJsonElement(body) }.getOrNull()
            fun fromResp(p: String?): String? = p?.let { resp?.let { r -> JsonPath.text(r, it) } }

            val realQuality = s.qualityBy.firstOrNull { r ->
                if (r.equals != null) fromResp(r.path)?.equals(r.equals, ignoreCase = true) == true
                else if (r.contains != null) fromResp(r.path)?.contains(r.contains, ignoreCase = true) == true
                else if (r.min != null) {
                    val raw = fromResp(r.path)
                    (raw?.toLongOrNull() ?: raw?.toDoubleOrNull()?.toLong() ?: -1L) >= r.min
                } else false
            }?.quality ?: tier.quality

            val realFormat = fromResp(tier.formatFrom ?: s.formatFrom)
                ?: if (s.formatFromUrl) formatOf(finalUrl, tier.format) else tier.format
            val sizePath = tier.sizeFrom ?: s.sizeFrom
            val realSize = sizeBytesOf(fromResp(sizePath))

            return StreamInfo(
                url = finalUrl,
                quality = realQuality,
                sizeBytes = realSize,
                format = realFormat,
                // 播放时的头必须带上：htqyy 的 CDN 没 Referer 直接 403
                headers = playHs,
            )
        }
        return null
    }

    /**
     * 探活：只问「这个地址能不能连」，不把整首读进内存。
     *
     * 用 `Range: bytes=0-0` 要一个字节：CDN 回 206 就说明可播；不支持 Range 的回 200 也算活；
     * 回 416（区间不合法）同样是「地址存在」。404/403 一律算死。
     * 网络异常吞掉返回 false——探活失败不该让整条降级链抛异常。
     */
    /**
     * 跑一次「先问一句」的请求，把取到的值加上 `p.` 前缀返回。
     *
     * 前缀是为了和 `extra` / 内建变量分开：`${p.playId}` 一眼能看出它来自前置请求，
     * 也不会和某个源自己的 `vars` 撞名。
     */
    private suspend fun runStep(st: StepSpec, ctx: Map<String, String>): Map<String, String> {
        val body = net.call(
            st.url, st.method, st.params, st.headers, st.raw, ctx,
            sign = st.sign, body = st.body, contentType = st.contentType, bodyJson = st.bodyJson,
        )
        // 空串也算取到了：`default: ""` 是「这个字段可能没有」的正经写法（荔枝的 trackUrl
        // 搜索时给了、主播页没给），丢掉会让后面那句 `${p.track}` 报「变量没定义」
        val got = st.take.mapNotNull { (k, r) ->
            extractFrom(body, r)?.let { k to it }
        }.toMap()
        // 少一个值，后面模板里那句 ${p.x} 就填不出来；在这里报清楚，比在 fill() 里报「变量没定义」好查
        val missing = st.take.keys - got.keys
        if (missing.isNotEmpty()) throw Fails.schema("$id 前置请求缺字段：${missing.joinToString(",")}")
        return got.mapKeys { "p.${it.key}" }
    }

    /**
     * 跑一串带状态的步骤，把每步 `take` 到的值累进 ctx 给后面用。
     *
     * 和 `prepare` 的区别：`prepare` 只有一步、结果前缀 `p.`；这里可以六步、每步有名字、
     * 还能轮询（夸克转存建任务后要等 `data.status == 2` 才拿得到 fid）。
     * 返回 (直链, 最终 ctx)；直链来自 `urlPath` 或最后一步唯一那个 take。
     */
    private suspend fun runFlow(
        steps: List<FlowStep>,
        seed: Map<String, String>,
        urlPath: String?,
        sharedHeaders: Map<String, String>,
    ): Pair<String, Map<String, String>> {
        var ctx = seed
        var lastBody = ""
        var lastTaken: Map<String, String> = emptyMap()

        for (step in steps) {
            val poll = step.poll
            val rounds = poll?.times?.coerceIn(1, 10) ?: 1
            // 一步可以带备选：黑山的 FLAC 通道（t=0）对少数歌不给链接，得退到 MP3（t=1）——那是换地址；
            // 5song 的下载接口地址固定，变的是 body 里的 `t`——那是换 body（`altBodies`）。
            // 两种候选统一成「(地址, body) 变体」，主变体取不到值就依次换，全试完才报错。
            val variants: List<Pair<String, String?>> = if (step.step.altBodies.isNotEmpty()) {
                step.step.altBodies.map { step.step.url to it }
            } else {
                (listOf(step.step.url) + step.step.alt).map { it to step.step.bodyJson }
            }
            var taken: Map<String, String> = emptyMap()
            var done = false
            var lastErr: Throwable? = null
            for ((ui, variant) in variants.withIndex()) {
                val (u, bodyJsonOfVariant) = variant
                try {
                    for (i in 0 until rounds) {
                        lastBody = net.call(
                            u, step.step.method, step.step.params,
                            // 一步没写 headers 就继承 stream.headers——夸克那六步同一套 UA/Referer，写六遍没意义
                            step.step.headers.ifEmpty { sharedHeaders },
                            step.step.raw, ctx, sign = step.step.sign, body = step.step.body,
                            contentType = step.step.contentType, bodyJson = bodyJsonOfVariant,
                            // 整串步骤共用一条 Cookie 罐：详情页 Set-Cookie 发给下一步
                            client = flowClient,
                        )
                        taken = step.step.take.mapNotNull { (k, r) ->
                            extractFrom(lastBody, r)?.takeIf { it.isNotBlank() }?.let { k to it }
                        }.toMap()
                        val missing = step.step.take.keys - taken.keys
                        if (missing.isNotEmpty()) {
                            throw Fails.schema("$id 流程 ${step.name} 缺字段：${missing.joinToString(",")}")
                        }
                        if (poll == null) { done = true; break }
                        val now = runCatching {
                            JsonPath.text(AppJson.parseToJsonElement(lastBody), poll.path)
                        }.getOrNull()
                        if (now == poll.until) { done = true; break }
                        if (i == rounds - 1) {
                            throw Fails.schema(
                                "$id 流程 ${step.name} 轮询 $rounds 次仍未到 ${poll.path}=${poll.until}（当前 $now）"
                            )
                        }
                        YLog.i(log, "$id 流程 ${step.name} 等 ${poll.path}=$now，${poll.delayMs}ms 后再问")
                        delay(poll.delayMs)
                    }
                    lastErr = null
                    break
                } catch (e: Throwable) {
                    lastErr = e
                    if (ui < variants.size - 1) {
                        YLog.i(log, "$id 流程 ${step.name} 主候选没成（${e.message}），换备选 ${u.take(60)}")
                    }
                }
            }
            lastErr?.let { throw it }
            if (!done) throw Fails.schema("$id 流程 ${step.name} 没跑完")
            ctx = ctx + taken
            lastTaken = taken
            YLog.i(log, "$id 流程 ${step.name} -> " + taken.entries.joinToString(" ") { "${it.key}=${it.value.take(28)}" })
        }

        val direct = when {
            urlPath != null -> extractFrom(lastBody, FieldRule(path = urlPath)).orEmpty()
            lastTaken.size == 1 -> lastTaken.values.first()
            else -> ""
        }
        return direct to ctx
    }


    private suspend fun alive(url: String, headers: Map<String, String>, raw: Boolean): Boolean =
        runCatching {
            val code = net.fetch(url, headers + mapOf("Range" to "bytes=0-0"), raw, null).code
            code in 200..299 || code == 416
        }.getOrDefault(false)

    /**
     * 播放头：先按模板填好，再看最终直链的 host 有没有要在 [off] 里摘掉的键。
     *
     * 聚合站的直链会转到酷我 CDN，那边只认 UA；按源判会把另外几家的 Referer 一起摘掉，
     * 所以判据只能是地址本身。host 按「包含」匹配，写 `kuwo.cn` 就够。
     */
    private fun playHeadersOf(
        play: Map<String, String>,
        off: Map<String, List<String>>,
        url: String,
        ctx: Map<String, String>,
    ): Map<String, String> {
        val filled = play.mapValues { (_, v) -> fill(v, ctx) }
        if (off.isEmpty()) return filled
        val host = runCatching { url.toHttpUrlOrNull()?.host.orEmpty() }.getOrDefault("")
        if (host.isEmpty()) return filled
        val drop = off.entries.filter { host.contains(it.key, ignoreCase = true) }
            .flatMap { it.value }
        if (drop.isEmpty()) return filled
        return filled.filterKeys { k -> drop.none { it.equals(k, ignoreCase = true) } }
    }

    /**
     * 体积：数字就按字节，带单位的按单位换算（乐多多/米兔这类聚合站给的是 `8.01 MB` 这种人类可读串）。
     *
     * 认 K/M/G 与 KB/MB/GB，按 1024 进位——和安卓文件管理器显示的口径一致，别用 1000 骗自己。
     */
    private fun sizeBytesOf(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val t = text.trim()
        t.toLongOrNull()?.let { return it }
        t.toDoubleOrNull()?.let { return it.toLong() }
        val num = Regex("""(\d+(?:\.\d+)?)""").find(t)?.groupValues?.get(1)?.toDoubleOrNull() ?: return 0L
        val unit = Regex("""[A-Za-z]+""").find(t)?.value?.uppercase().orEmpty()
        val factor = when {
            unit.startsWith("G") || unit.startsWith("T") -> 1024L * 1024 * 1024
            unit.startsWith("M") -> 1024L * 1024
            unit.startsWith("K") -> 1024L
            else -> 1L
        }
        return (num * factor).toLong()
    }

    private fun formatOf(url: String, fallback: String): String = when {
        url.contains(".flac") -> "flac"
        url.contains(".ogg") -> "ogg"
        url.contains(".m4a") -> "m4a"
        else -> fallback
    }

    /**
     * flow 专用客户端：一条**内存 Cookie 罐**串起整串步骤。
     *
     * 5song 的取流要「先开详情页 → 再 POST 下载接口」，凭据在详情页的 `Set-Cookie` 里
     * （`secure_guest_token` 是 HttpOnly，页面正文里抠不到，`boot` 那种正则抓法拿它没辙）。
     * 只有会话罐能表达这种「上一步发给我的，下一步带回去」。
     *
     * `newBuilder()` 克隆 `Http.client`：并发闸、节奏闸、登录态注入、连接池全都保留，
     * Cookie 也不会跨域名串——罐子按域名匹配，5song 的 token 不会跑到夸克请求上。
     */
    private val flowClient by lazy {
        Http.client.newBuilder()
            .addInterceptor(com.yanchi.music.core.network.SessionCookies())
            .build()
    }

    /**
     * 按直链后缀报音质（`qualityFromUrl`）。
     *
     * 夸克系一条链接背后可能是 FLAC 也可能是 MP3，详情页里写的格式到了这步已经拿不到；
     * 后缀是唯一还能拿到的事实。判不出来就退回声明值，不硬编一个更好听的说法。
     */
    private fun qualityOfUrl(url: String, fallback: Quality): Quality {
        val u = url.lowercase()
        return when {
            u.contains(".flac") || u.contains(".wav") || u.contains(".ape") || u.contains(".aiff") -> Quality.LOSSLESS
            u.contains(".mp3") || u.contains(".m4a") || u.contains(".aac") -> Quality.HIGH
            else -> fallback
        }
    }

    /**
     * 按 rank 过滤掉比偏好更高的档；配置顺序就是尝试顺序。
     *
     * [all] 打开时，先试不高于偏好的档，全失败再把剩下的按声明顺序补上——千千原来就是
     * 「选标准 → 1、2、3 依次试」，不开这个会让「选标准」在 rate=1 没授权时直接判死。
     */
    private fun orderedTiers(tiers: List<Tier>, preferred: Quality, all: Boolean): List<Tier> {
        val fit = tiers.filter { it.quality.rank <= preferred.rank }.ifEmpty { tiers.takeLast(1) }
        return if (all) fit + tiers.filter { it !in fit } else fit
    }

    // ---------------- 小工具 ----------------

    private fun fill(tpl: String, ctx: Map<String, String>): String = DeclText.fill(tpl, ctx, id)

    private fun extractFrom(body: String, r: FieldRule): String? = DeclText.extractFrom(body, r, id)
}
