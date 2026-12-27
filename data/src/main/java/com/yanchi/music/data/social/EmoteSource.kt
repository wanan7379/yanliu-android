package com.yanchi.music.data.social

import android.content.Context
import kotlinx.coroutines.CoroutineScope

/**
 * 「一个站的表情包」这个能力。
 *
 * 为什么要有这层：0.24.0 之前界面是这么写的 —— `if (platform == "douyin") DouyinEmotes.groups()
 * else EmotePacks.groups()`，六处。这意味着**界面认识抖音和 B 站这两个具体实现**，
 * 再加一个站就要再改六处。念澄的口径是「UI 不许直接操作内容源」，表情包也是源的一部分。
 *
 * 现在：两家各自实现这个接口、在 `SourceList.registerAll` 里注册，
 * 界面统一写 `SourceRegistry.emote(platform).groups()`，`platform` 是数据自带的字段，
 * 界面不知道也不关心它背后是哪个类。没注册的站拿到 [NoEmotes]，行为就是「没有表情」，不崩。
 *
 * 放在 `:data/social` 而不是 `:data/source`：它和评论/弹幕模型（[EmoteGroup]）是一族的，
 * 不参与音乐源的注册（`SourceRegistry.sources` 里那些是 MusicSource，这是另一条线）。
 */
interface EmoteSource {
    /** 站 id，与评论/弹幕里 `platform` 字段同值（`"bilibili"` / `"douyin"`） */
    val id: String

    /** 远端表里有多少个码（给「内容源」页和缓存页报数用） */
    fun remoteCount(): Int

    /** 分组后的表情表，按站方给的顺序 */
    fun groups(): List<EmoteGroup>

    /** 已经落到本地的图有多少张 */
    fun localCount(): Int

    /** 码 → 本地文件路径。只含已落盘的，弹幕层靠它决定画图还是显示文字 */
    fun localSnapshot(): Map<String, String>

    /** 码 → 可用地址（本地优先、其次远端）。`own` 是这条弹幕/评论自己带的表，优先级最高 */
    fun merged(own: Map<String, String>): Map<String, String>

    /** 这一站的图占了多少字节（缓存页统计） */
    fun bytes(ctx: Context): Long

    /** 清掉这一站已落盘的图与索引 */
    fun clear(ctx: Context)

    /** 表/图的版本号，变了界面要重取一次（下载完成后自增） */
    val rev: Int

    /** 确保表和图都落地。失败不抛，只写日志 —— 表情包缺了不该让评论打不开 */
    suspend fun ensure(ctx: Context, scope: CoroutineScope)
}

/**
 * 没有注册表情包的站。
 *
 * 返回空而不是让界面判 null：抖音以前没接评论时就是这种状态，
 * 界面写 `?.` 一路判空会散成十几处，不如给一个「什么都是空」的实现。
 */
object NoEmotes : EmoteSource {
    override val id = ""
    override fun remoteCount() = 0
    override fun groups(): List<EmoteGroup> = emptyList()
    override fun localCount() = 0
    override fun localSnapshot(): Map<String, String> = emptyMap()
    override fun merged(own: Map<String, String>): Map<String, String> = own
    override fun bytes(ctx: Context) = 0L
    override fun clear(ctx: Context) = Unit
    override val rev: Int get() = 0
    override suspend fun ensure(ctx: Context, scope: CoroutineScope) = Unit
}
