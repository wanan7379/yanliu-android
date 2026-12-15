package com.yanchi.music.core.quark

/**
 * 「合集/整包」标记：黑山、5song 这类站很多条目不是单曲，而是一个分享包里塞了整张专辑。
 * 点播时只能转存整个包、播包里最大的那个文件，条目名和实际播放内容不是一回事，
 * 所以在副标题上明确标出来，别让人以为点一首只会得到一首。
 *
 * 判断依据只有标题关键词（站点并不给曲目数），所以是「大概率」而不是断言。
 */
object CollectionTag {
    private val keywords = listOf(
        "合集", "专辑", "全集", "整张", "打包", "大包", "歌曲集", "精选集", "串烧", "全收录", "无损合辑",
    )

    fun isCollection(title: String): Boolean = keywords.any { title.contains(it) }

    /** 把原副标题（格式/专辑名）包装一层；命中合集则前置标记 */
    fun decorate(title: String, detail: String): String =
        if (isCollection(title)) "合集·播包内一首｜$detail" else detail
}
