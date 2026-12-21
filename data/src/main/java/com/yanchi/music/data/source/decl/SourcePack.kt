package com.yanchi.music.data.source.decl

import android.content.Context
import com.yanchi.music.core.log.YLog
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

    /** 启动时把外置目录建出来，adb push 的时候不用自己 mkdir */
    @Suppress("unused")
    fun ensureDir(ctx: Context): File =
        File(ctx.filesDir, DIR).apply { if (!exists()) mkdirs() }

    private fun assetNames(ctx: Context): List<String> =
        runCatching {
            ctx.assets.list(DIR)?.filter { it.endsWith(".json", ignoreCase = true) }.orEmpty()
        }.getOrDefault(emptyList())

    private fun readAsset(ctx: Context, name: String): SourceConfig =
        ctx.assets.open("$DIR/$name").use { input ->
            SourceConfigParser.parse(input.bufferedReader().readText())
        }
}
