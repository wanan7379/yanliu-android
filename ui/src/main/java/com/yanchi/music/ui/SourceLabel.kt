package com.yanchi.music.ui

import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.SourceRegistry

/**
 * 界面上显示的来源短名。
 *
 * **这里不写任何具体源名**：名字统一由 `SourceRegistry.label(id)` 给，
 * 否则每接一个新源，界面就会露出裸 id。
 */
fun sourceLabel(id: String): String = SourceRegistry.label(id)

/** 当前**开着**的音源个数（「N 个源」这类文案用；关掉的源不该算进曲库口径） */
fun libSourceCount(): Int = SourceRegistry.online().count { SourceToggle.isEnabled(it.id) }

/**
 * 「曲库来自 XX、YY 等 N 个源」里的名字部分。
 *
 * 只取开着的源，最多三个，再多用「等」收尾。
 */
fun libSourceNames(): String {
    val on = SourceRegistry.online().filter { SourceToggle.isEnabled(it.id) }
    if (on.isEmpty()) return "（当前没有开启的内容源）"
    val head = on.take(3).joinToString("、") { it.displayName }
    return if (on.size > 3) "$head 等" else head
}
