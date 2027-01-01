package com.yanchi.music.data.source.decl

import android.content.Context
import com.yanchi.music.core.log.YLog
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.yanchi.music.data.source.MediaKind
import java.io.File

/**
 * 声明式源的装载器。两个来源，一个覆盖另一个：
 *
 * - `assets/sources/` 下随包走的那些 json：等于「出厂配置」。它和编译期写死的实现一样可靠，
 *   但它**不参与**外部覆盖时的兜底比较——外部那份坏了，退回的是它。
 * - `filesDir/sources/` 下的 json：外置那份，同 id 整份替换内置。改完重启即生效，不用重新出包。
 *
 * 为什么不一上来就做成「联网拉配置」：拉配置要先有域名，域名本身又是硬编码，
 * 等于把刚拆掉的东西换个地方再写一遍。真要联网，等分发需求真的出现了再说。
 *
 * 装载失败一律不抛：宁可用回内置实现，也不能因为一个坏的 JSON 让整个源从列表里消失。
 */
object SourcePack {

    /** assets 下的目录名，也是 filesDir 下的目录名 */
    const val DIR = "sources"

    private const val LOG = "sourcepack"

    fun load(ctx: Context): List<SourceConfig> {
        val merged = LinkedHashMap<String, SourceConfig>()

        val assets = assetNames(ctx)
        if (assets.isEmpty()) {
            // 不是致命错误，但必须留痕：手写的实现已经删了，配置再读不到，这个源就凭空消失
            YLog.w(LOG, "assets/$DIR 下一个 json 都没读到，声明式源将全部缺失")
        }
        for (name in assets) {
            runCatching { readAsset(ctx, name) }
                .onSuccess { merged[it.id] = it }
                .onFailure { YLog.w(LOG, "内置 $name 解析失败，跳过：${it.message}") }
        }

        val dir = File(ctx.filesDir, DIR)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json", ignoreCase = true) }
            ?.sortedBy { it.name }
            .orEmpty()

        for (f in files) {
            runCatching { SourceConfigParser.parse(f.readText()) }
                .onSuccess { cfg ->
                    val replaced = merged.containsKey(cfg.id)
                    merged[cfg.id] = cfg
                    YLog.i(LOG, "外置配置 ${if (replaced) "覆盖" else "新增"} ${cfg.id}（${f.name}）")
                }
                .onFailure { YLog.w(LOG, "外置配置 ${f.name} 解析失败，保留原实现：${it.message}") }
        }

        if (merged.isNotEmpty()) {
            YLog.i(LOG, "声明式配置 ${merged.size} 个：${merged.keys.joinToString(",")}")
        }
        return merged.values.toList()
    }


    // ---------------- 脚本源（engine = js）----------------

    /**
     * 脚本源的目录：`assets/sources/js/`。
     *
     * 一个源两个文件：`<id>.json` 写元信息（在哪个页面里跑、灌哪份登录态、公告、超时），
     * `<id>.js` 写 `VG` 对象。分开放是为了让配置文件能像别的源一样被导出、导入、对比，
     * 而脚本本体不跟 JSON 混在一起（否则一个坏字符就把整份配置弄成非法 JSON）。
     *
     * 读不到脚本一律跳过这个源并留痕：脚本源没有「退回手写实现」这条路，
     * 因为它是把一个源整条迁过来的，缺脚本就是缺源。
     */
    fun loadJs(ctx: Context): List<JsSource> {
        val names = runCatching {
            ctx.assets.list("$DIR/js")?.filter { it.endsWith(".json", ignoreCase = true) }.orEmpty()
        }.getOrDefault(emptyList())
        if (names.isEmpty()) return emptyList()
        val out = mutableListOf<JsSource>()
        for (name in names) {
            runCatching {
                val meta = ctx.assets.open("$DIR/js/$name").use { input ->
                    com.yanchi.music.core.json.AppJson.parseToJsonElement(
                        input.bufferedReader().readText(),
                    ).jsonObject
                }
                fun str(k: String) = meta[k]?.jsonPrimitive?.contentOrNull
                val id = str("id") ?: error("缺 id")
                val page = str("page") ?: error("缺 page")
                val scriptFile = str("script") ?: "$id.js"
                val script = ctx.assets.open("$DIR/js/$scriptFile").use { it.bufferedReader().readText() }
                if (!script.contains("VG")) error("$scriptFile 里没有 VG 对象")
                val kinds = (meta["kinds"] as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?.mapNotNull { runCatching { MediaKind.valueOf(it.uppercase()) }.getOrNull() }
                    ?.toSet()
                    ?.takeIf { it.isNotEmpty() }
                    ?: setOf(MediaKind.AUDIO)
                val src = JsSource(
                    id = id,
                    displayName = str("name") ?: id,
                    pageUrl = page,
                    script = script,
                    cookieHost = str("cookieHost"),
                    group = str("group") ?: com.yanchi.music.data.source.SourceSpec.GROUP_AGGREGATE,
                    note = str("note") ?: "脚本源",
                    login = str("login")?.toBooleanStrictOrNull() ?: false,
                    kinds = kinds,
                    timeoutMs = str("timeoutMs")?.toLongOrNull() ?: 30_000,
                    mobileUa = str("mobileUa")?.toBooleanStrictOrNull() ?: true,
                )
                out += src
                src
            }.onSuccess {
                YLog.i(LOG, "脚本源 ${it.id}（${it.displayName}）已装载")
            }.onFailure {
                YLog.w(LOG, "脚本源 $name 装载失败，跳过：${it.message}")
            }
        }
        return out
    }

    /**
     * 直播**脚本**源：`assets/sources/js/live/<id>.json` + `<id>.js`。
     *
     * 单独一个子目录，和音乐脚本源（`assets/sources/js/<id>.json`）分开：两者的 `VG` 出口不是
     * 同一套（那边是 search/stream/album*，这边是 live*），混在一个目录里装载器就得靠猜。
     * 判据、能力边界见 [JsLiveSource]。
     */
    fun loadJsLive(
        ctx: Context,
        /** 取同 id 的手写直播源当兜底（取流/弹幕/关注由它提供），null = 没有 */
        baseOf: (String) -> com.yanchi.music.data.source.LiveSource? = { null },
    ): List<JsLiveSource> {
        val names = runCatching {
            ctx.assets.list("$DIR/js/live")?.filter { it.endsWith(".json", ignoreCase = true) }.orEmpty()
        }.getOrDefault(emptyList())
        if (names.isEmpty()) return emptyList()
        val out = mutableListOf<JsLiveSource>()
        for (name in names) {
            runCatching {
                val meta = ctx.assets.open("$DIR/js/live/$name").use { input ->
                    com.yanchi.music.core.json.AppJson.parseToJsonElement(
                        input.bufferedReader().readText(),
                    ).jsonObject
                }
                fun str(k: String) = meta[k]?.jsonPrimitive?.contentOrNull
                val id = str("id") ?: error("缺 id")
                val page = str("page") ?: error("缺 page")
                val scriptFile = str("script") ?: "$id.js"
                val script = ctx.assets.open("$DIR/js/live/$scriptFile").use {
                    it.bufferedReader().readText()
                }
                if (!script.contains("VG")) error("$scriptFile 里没有 VG 对象")
                val sorts = (meta["areaSorts"] as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?.filter { it.isNotBlank() }
                    .orEmpty()
                val src = JsLiveSource(
                    id = id,
                    liveName = str("liveName") ?: id,
                    pageUrl = page,
                    script = script,
                    cookieHost = str("cookieHost"),
                    timeoutMs = str("timeoutMs")?.toLongOrNull() ?: 30_000,
                    searchable = str("searchable")?.toBooleanStrictOrNull() ?: true,
                    hasAreas = str("hasAreas")?.toBooleanStrictOrNull() ?: true,
                    areaSorts = sorts,
                    secondKind = str("secondKind")?.uppercase()
                        ?.let { k -> runCatching { com.yanchi.music.data.model.LiveSecond.valueOf(k) }.getOrNull() }
                        ?: com.yanchi.music.data.model.LiveSecond.NONE,
                    base = baseOf(id),
                )
                out += src
                src
            }.onSuccess {
                YLog.i(LOG, "直播脚本源 ${it.id}（${it.liveName}）已装载")
            }.onFailure {
                YLog.w(LOG, "直播脚本源 $name 装载失败，跳过：${it.message}")
            }
        }
        return out
    }

    /** 启动时把外置目录建出来，adb push 的时候不用自己 mkdir */
    @Suppress("unused")
    fun ensureDir(ctx: Context): File =
        File(ctx.filesDir, DIR).apply { if (!exists()) mkdirs() }

    /**
     * 直播源的目录：`assets/sources/live/`。
     *
     * 单独一个子目录而不是混在 `assets/sources/` 里：两者同 id 但**不是同一个源**
     * （音乐源那份是「搜歌/取流」的形状，直播这份是分区/推荐列表），放一起
     * 装载器就得靠猜。读不到就跳过，手写那份还在。
     */
    fun loadLive(ctx: Context): List<LiveConfig> {
        val names = runCatching {
            ctx.assets.list("$DIR/live")?.filter { it.endsWith(".json", ignoreCase = true) }.orEmpty()
        }.getOrDefault(emptyList())
        if (names.isEmpty()) return emptyList()
        val out = mutableListOf<LiveConfig>()
        for (name in names) {
            runCatching {
                ctx.assets.open("$DIR/live/$name").use { input ->
                    LiveConfigParser.parse(input.bufferedReader().readText())
                }
            }.onSuccess {
                out += it
                YLog.i(LOG, "直播配置 ${it.id}（${it.liveName}）已装载")
            }.onFailure {
                YLog.w(LOG, "直播配置 $name 装载失败，跳过：${it.message}")
            }
        }
        return out
    }

    /** 导入结果：装到哪一份、叫什么、有没有盖掉同名源 */
    data class Imported(val id: String, val displayName: String, val replaced: Boolean, val cfg: SourceConfig)

    /**
     * 从一段 JSON 文本导入一份外置配置。
     *
     * 顺序是「先解析 → 再落盘」，坏 JSON 不会在 `filesDir/sources/` 里留半份东西；
     * 落盘名用 **id** 而不是原名，同一个源重复导入只会覆盖自己，不会攒出一堆副本。
     * 解析里已经跑过 sign 自检，所以能落盘的基本就是能用的。
     */
    fun importText(ctx: Context, text: String): Result<Imported> = runCatching {
        val cfg = SourceConfigParser.parse(text)
        val dir = ensureDir(ctx)
        val target = File(dir, "${cfg.id}.json")
        val replaced = target.exists() || builtin(ctx, cfg.id) != null
        // 先写临时文件再 rename：中途断电不会留下半截 JSON 把源弄坏
        val tmp = File(dir, "${cfg.id}.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
        YLog.i(LOG, "导入外置配置 ${cfg.id}（${cfg.displayName}）→ ${target.name}")
        Imported(cfg.id, cfg.displayName, replaced, cfg)
    }

    /** 外置目录里现有的配置 id（用于「已导入」列表和移除） */
    fun importedIds(ctx: Context): List<String> =
        File(ctx.filesDir, DIR)
            .listFiles { f -> f.isFile && f.name.endsWith(".json", ignoreCase = true) }
            ?.map { it.name.removeSuffix(".json") }
            ?.sorted()
            .orEmpty()

    /** 删掉外置那份。返回 true 表示真删了文件（调用方负责决定要不要回退到出厂版本） */
    fun removeImported(ctx: Context, id: String): Boolean {
        val f = File(File(ctx.filesDir, DIR), "$id.json")
        val gone = f.exists() && f.delete()
        if (gone) YLog.i(LOG, "移除外置配置 $id")
        return gone
    }

    /** 出厂版本（assets 里那份），删掉外置后用它回退 */
    fun builtin(ctx: Context, id: String): SourceConfig? = runCatching {
        val name = assetNames(ctx).firstOrNull { it.removeSuffix(".json") == id } ?: return null
        readAsset(ctx, name)
    }.getOrNull()

    private fun assetNames(ctx: Context): List<String> =
        runCatching {
            ctx.assets.list(DIR)?.filter { it.endsWith(".json", ignoreCase = true) }.orEmpty()
        }.getOrDefault(emptyList())

    private fun readAsset(ctx: Context, name: String): SourceConfig =
        ctx.assets.open("$DIR/$name").use { input ->
            SourceConfigParser.parse(input.bufferedReader().readText())
        }
}
