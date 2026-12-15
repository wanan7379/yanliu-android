package com.yanchi.music.ui.text

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

/**
 * 评论正文渲染：接口真给了表情图就画图，没给就原样留码。
 *
 * B 站评论的 `content.emote` 是「正文里的码 → 图 URL」的表（2026-12-14 实测：键就是 `[笑哭]`，
 * 值里有 `text`/`url`）。以前这里拿 Unicode emoji 假扮（`[笑哭]` → 😂），看着像但不是站上那张图；
 * 现在只认真图。拿不到 URL 的表情一律保留原码，不许自己编。
 *
 * 排版为什么用 FlowRow 而不是 `AnnotatedString` + inlineContent：这套 Compose（BOM 2026.12，
 * ui-text 1.8.2）的 `AnnotatedString.Builder` 已经没有 `appendInlineContent` 了（javap 确认过），
 * 与其绕，不如按「文字段 / 表情段」切开排：中文长句在段内照常自动换行，只有表情处成为段边界。
 */
private sealed interface Seg {
    data class Txt(val s: String) : Seg
    data class Emo(val code: String, val url: String) : Seg
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EmoteText(
    text: String,
    emotes: Map<String, String>,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val used = emotes.isNotEmpty() && emotes.keys.any { text.contains(it) }
    if (!used) {
        Text(text, color = color, fontSize = fontSize, lineHeight = lineHeight, modifier = modifier)
        return
    }
    val segs = splitSegments(text, emotes)
    FlowRow(modifier = modifier) {
        for (seg in segs) {
            when (seg) {
                is Seg.Txt -> Text(seg.s, color = color, fontSize = fontSize, lineHeight = lineHeight)
                is Seg.Emo -> AsyncImage(
                    model = seg.url,
                    contentDescription = seg.code,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(emoteSide(fontSize)),
                )
            }
        }
    }
}

/** 表情方块边长：字号的 1.25 倍（比字高一点，和站上观感接近，也不撑开行高） */
private fun emoteSide(fontSize: TextUnit): androidx.compose.ui.unit.Dp =
    androidx.compose.ui.unit.Dp(fontSize.value * 1.25f)

private fun splitSegments(text: String, emotes: Map<String, String>): List<Seg> {
    val out = ArrayList<Seg>()
    val buf = StringBuilder()
    var i = 0
    while (i < text.length) {
        val hit = emotes.keys.firstOrNull { text.startsWith(it, i) }
        if (hit != null) {
            if (buf.isNotEmpty()) {
                out += Seg.Txt(buf.toString())
                buf.clear()
            }
            out += Seg.Emo(hit, emotes.getValue(hit))
            i += hit.length
        } else {
            buf.append(text[i])
            i++
        }
    }
    if (buf.isNotEmpty()) out += Seg.Txt(buf.toString())
    return out
}
