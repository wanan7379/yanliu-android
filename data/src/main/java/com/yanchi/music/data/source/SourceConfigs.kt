package com.yanchi.music.data.source

import android.content.Context
import com.yanchi.music.data.source.decl.SourcePack

/**
 * 外置源配置（`filesDir/sources` 下的 json）的**门面**：导入、列出、移除。
 *
 * 界面只需要「装 / 列 / 卸」这三件事，不需要认识声明式引擎的装载器。
 * 以前内容源页直接 `import com.yanchi.music.data.source.decl.SourcePack`，
 * 于是界面文件里出现了引擎内部类型（`SourcePack.Imported` 里带着 `SourceConfig`），
 * 「界面不认声明式引擎」这条边界就守不住了。
 *
 * 这里把「解析写盘 → 装进注册表」合成一次调用，界面拿到的只有 id / 名字 / 是否覆盖，
 * 不再中转引擎内部对象；移除时顺带把出厂配置装回去，省得界面自己判有没有内置那份。
 */
object SourceConfigs {

    /** 一次导入的结果：装成了哪个源、叫什么、有没有盖掉同名的那份 */
    data class Imported(val id: String, val displayName: String, val replaced: Boolean)

    /** 当前外置配置的 id 列表（已按字母排序，界面直接显示） */
    fun importedIds(ctx: Context): List<String> = SourcePack.importedIds(ctx)

    /**
     * 导入一份配置文本并**立刻装进注册表**，不用重启。
     * 坏 JSON / 签名不对时返回失败，`message` 直接可以给用户看。
     */
    fun importText(ctx: Context, text: String): Result<Imported> =
        SourcePack.importText(ctx, text).map { imp ->
            SourceRegistry.registerDeclared(imp.cfg)
            Imported(imp.id, imp.displayName, imp.replaced)
        }

    /**
     * 移除一份外置配置。
     * 返回 true = 这个源有出厂配置且已重新装回注册表（界面据此说「回到出厂配置」）；
     * false = 没有出厂那份，重启后才会彻底消失。
     */
    fun removeImport(ctx: Context, id: String): Boolean {
        SourcePack.removeImported(ctx, id)
        val builtin = SourcePack.builtin(ctx, id) ?: return false
        SourceRegistry.registerDeclared(builtin)
        return true
    }
}
