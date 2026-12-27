package com.yanchi.music.ui

import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.SourceRegistry

/**
 * 界面上显示的来源短名。
 *
 * 0.23.3：**这里不再写任何具体的源名**。原来 `"douyin"` / `"bilibili"` 两行是抖音还没注册进
 * 注册表时的兜底，后来抖音注册了也没人删 —— 但留着它就是「界面认源」：
 * 每接一个新源，别处漏了都会在这里露出裸 id。名字统一由 `SourceRegistry.label(id)` 给。
 */
fun sourceLabel(id: String): String = SourceRegistry.label(id)

/** 当前**开着**的音源个数（「N 个源」这类文案用；关掉的源不该算进曲库口径） */
fun libSourceCount(): Int = SourceRegistry.online().count { SourceToggle.isEnabled(it.id) }

/**
 * 「曲库来自 XX、YY 等 N 个源」里的名字部分。
 *
 * 以前这句写死「网易云、酷我、咪咕」：用户把网易云关掉之后，关于页还在说曲库来自网易云。
 * 现在只取开着的源，最多三个，再多用「等」收尾。
 */
fun libSourceNames(): String {
    val on = SourceRegistry.online().filter { SourceToggle.isEnabled(it.id) }
    if (on.isEmpty()) return "（当前没有开启的内容源）"
    val head = on.take(3).joinToString("、") { it.displayName }
    return if (on.size > 3) "$head 等" else head
}
