package com.yanchi.music.data.social

/**
 * 往输入框里插一个表情码，算「新文本 + 新光标」。
 *
 * 为什么在数据层：这块最容易错的地方不是 UI 而是光标算术 —— 有选区时该替换还是追加、
 * 插完光标落码前还是码后、超长要不要吞掉。放 `ui` 模块单测跑不起来（那个模块没配
 * test 源集），所以下沉成纯函数跟 [EmoteGroupCodec] 做伴，界面只调它。
 *
 * @return null = 这次插入会让正文超长，调用方原样丢掉、不动输入框
 */
fun insertEmote(
    text: String,
    selStart: Int,
    selEnd: Int,
    code: String,
    limit: Int = 500,
): Pair<String, Int>? {
    if (code.isEmpty()) return null
    val a = selStart.coerceIn(0, text.length)
    val b = selEnd.coerceIn(a, text.length)
    val out = text.substring(0, a) + code + text.substring(b)
    if (out.length > limit) return null
    return out to (a + code.length)
}
