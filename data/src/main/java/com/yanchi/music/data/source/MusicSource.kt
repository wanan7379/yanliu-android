package com.yanchi.music.data.source

import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.source.PrimarySource
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.model.ArtistDetail
import com.yanchi.music.data.model.AlbumDetail
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.ArtistHit
import com.yanchi.music.data.model.ChartBrief
import com.yanchi.music.data.model.MvItem
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo

/**
 * 一个音乐源的契约。新增平台只要实现它，UI 和播放器不用改。
 */
interface MusicSource {
    val id: String
    val displayName: String

    /**
     * 源的元信息（名字、分组、类别、探测地址、有没有登录项）。
     * 默认只用 id/displayName/kinds 兜底；认真接的源覆盖成完整的 [SourceSpec]，
     * 这样内容源列表、登录对照都不用各存一份。
     */
    val spec: SourceSpec get() = SourceSpec(id = id, displayName = displayName, kinds = kinds)

    /**
     * 这个源提供哪几类内容。默认只当音频源；视频站、听书站、电台站各自覆盖。
     */
    val kinds: Set<MediaKind> get() = setOf(MediaKind.AUDIO)

    /**
     * 队列不够长时，允不允许「按同一个歌手再搜一批」来补歌。
     * 网易云关掉：它的搜索对同歌手召回太杂，补进来的一半不是同一个人。
     */
    val topUpByArtist: Boolean get() = true

    /**
     * 这个源的**主业**是哪一类。`kinds` 回答「能不能」，这里回答「是不是」：
     * B 站 kinds 同时含 AUDIO 与 VIDEO，它是视频站，不该被选成音乐主力源。
     *
     * 默认推导：一源多类时含 VIDEO 就当视频站，否则取第一个声明的类。
     */
    val primaryKind: MediaKind
        get() = when {
            MediaKind.VIDEO in kinds -> MediaKind.VIDEO
            MediaKind.AUDIOBOOK in kinds -> MediaKind.AUDIOBOOK
            MediaKind.RADIO in kinds -> MediaKind.RADIO
            else -> MediaKind.AUDIO
        }

    /** 主业是不是音乐：只有它才该出现在「音乐主力源」候选中、才该往热歌池里交歌 */
    val isMusicSite: Boolean get() = primaryKind == MediaKind.AUDIO

    /**
     * 这个源在该分类下能给的「专辑 / 频道 / 主播」卡；默认没有。
     * `page` 从 0 起 —— 没有分页等于这类永远只有第一屏，中间层补不出量。
     */
    suspend fun albumCards(kind: MediaKind, keyword: String, size: Int = 6, page: Int = 0): List<AlbumHit> = emptyList()

    /** 歌手卡：只有音频站有，默认没有。`page` 从 0 起，理由同 [albumCards] */
    suspend fun artistCards(keyword: String, size: Int = 6, page: Int = 0): List<ArtistHit> = emptyList()

    /**
     * 视频 / MV 搜索。`page` 从 0 起，每页 [size] 条。
     *
     * 默认空 = 这个源不是视频站。只给一页的源（签名跟关键词绑死的抖音）第 0 页之后返回空即可，
     * 中间层会把它当「到底」。
     */
    suspend fun videoSearch(
        keyword: String,
        page: Int = 0,
        size: Int = 12,
        /**
         * 要不要把范围收成「音乐视频」：搜索页的「视频」与「MV」是两个 tab。
         * 中间层用槽位表达（`SourceSlot.MV` 就是 mvOnly），界面不用知道源会往关键词后补什么。
         */
        mvOnly: Boolean = false,
    ): List<MvItem> = emptyList()

    /**
     * 发现页「MV / 视频」这一栏的默认流（榜单式，可按页续接）。
     * 与 [videoSearch] 分工：那边回答「搜这个词有什么」，这边回答「这一栏现在有什么」。
     * 不是上下滑推荐池（那没有页码语义）。默认空 = 这个源没有这一栏。
     */
    suspend fun mvFeed(page: Int = 0, size: Int = 20): List<MvItem> = emptyList()

    /**
     * 音乐人页：热门歌曲 + 简介 + 专辑（通常两次请求）。默认 null = 这个源没有这一页，
     * 调用方继续问下一个。
     */
    suspend fun artistDetail(artistId: String): ArtistDetail? = null

    /**
     * 专辑 / 主播 / 频道 / 听书专辑的详情（展开成曲目列表）。
     * 默认 null = 这个 id 本源展开不了；界面不按 `sourceId` 硬分派。
     */
    suspend fun albumDetail(id: String): AlbumDetail? = null

    /**
     * 发现页「换一批」：这一类内容的默认流。
     * 没有榜单接口的站（荔枝）只能拿一批热词轮流搜、去重。
     */
    suspend fun albumFeed(kind: MediaKind, page: Int, size: Int = 12): List<AlbumHit> =
        albumCards(kind, "", size)

    suspend fun search(keyword: String, page: Int = 0, size: Int = 20): List<Song>

    /**
     * 内容源页「测一下」：没有可搜关键词的源自己给一套试法。
     *
     * 返回 null = 走通用探针（拿 `spec.probeKeyword` 真搜一次看回了几条）；
     * 返回字符串 = 本源自定义的结论，界面直接显示。抖音属于后者：它不是搜索源，
     * 拿「周杰伦 晴天」去问永远是 0 条，等于把结论说反了。
     */
    suspend fun selfProbe(budgetMs: Long): String? = null

    /**
     * 「全部测一下」这一轮里要不要带上它。默认带。
     * 抖音不参与：每测一次要起隐藏 WebView 现签十几秒，排队会把整轮拖到十几分钟。
     */
    val probeInBatch: Boolean get() = true

    /**
     * 能不能「试一下」。默认能。
     * 本地文件不能：拿关键词去本地库搜当然是 0 条，界面就成了「通但 0 条」。
     */
    val canProbe: Boolean get() = true

    /**
     * 这个源是不是「手机里的文件」，不是网络站。
     * 播放层用它判断「本地曲没有音质档位，切档只改设置、不重载」。
     */
    val localFile: Boolean get() = false

    /**
     * 这个源站内没有账号，取流要借另一个源的登录态（夸克分享站就是借 `"quark"`）。
     * null = 用自己的账号，或者真的免登录。
     */
    val loginViaSource: String? get() = null

    /**
     * 内容源列表里这个源那行「一句话状态」。默认 null = 界面用通用模板。
     * 抖音没有关键词搜索、懒人听书只有登录后才有得搜，模板会写成「直链实时解析」，
     * 这类文案归源自己说。
     */
    fun statusLine(state: com.yanchi.music.core.auth.AuthProbe.State): String? = null

    /**
     * 取可播放直链。直链带时效签名，每次播放前都要现解析，不能缓存 URL。
     * @return null 表示该曲目在当前条件下不可用（版权/VIP/接口失效）
     */
    suspend fun resolveStream(song: Song, preferred: Quality = Quality.EXHIGH): StreamInfo?

    suspend fun lyric(song: Song): String?

    /**
     * 歌词 + 译文（原文 LRC, 译文 LRC?）。
     * 有翻译版的源覆盖它；其余源默认只给原文、译文为 null。界面按「原文主行 + 译文次行」渲染。
     */
    suspend fun lyricPair(song: Song): Pair<String, String?>? = lyric(song)?.let { it to null }

    /**
     * 列表里没带封面的源（音乐库这类要按 pic_id 现问的），播放前来补一张。
     * 默认 null，表示该源自己也不提供封面。
     */
    suspend fun cover(song: Song): String? = null

    /** 搜索结果缺时长时补一次（咪咕列表不带时长）。不支持就返回 null */
    suspend fun enrichDuration(song: Song): Long? = null

    /** 可尝试的音质档位，用于 UI 展示「能拿到什么」 */
    fun supportedQualities(): List<Quality>

    /**
     * 这个源自己能提供的「榜」。声明式源在配置里写 `charts` 段，手写源在实现里返回。
     * 默认空 = 这个源没有榜，聚合时跳过。
     */
    suspend fun charts(): List<ChartBrief> = emptyList()

    /**
     * 拉某个榜的前 [limit] 首。
     *
     * 拿不到就返回空，不要抛：一个源挂了不该让「热歌」整块变空。
     * 返回的 `Song.sourceId` 必须是本源 id —— 这些歌会被混进队列，播放时按它分派取流。
     */
    suspend fun chartSongs(chartId: String, limit: Int = 30): List<Song> = emptyList()
}

object SourceRegistry {
    private val sources = linkedMapOf<String, MusicSource>()

    /**
     * 表情包能力注册表。与 [sources] 分开：表情包不是音乐源，不参与「几个源一起搜」「主力源」统计。
     */
    private val emoteSources = linkedMapOf<String, com.yanchi.music.data.social.EmoteSource>()

    fun registerEmote(e: com.yanchi.music.data.social.EmoteSource) {
        emoteSources[e.id] = e
    }

    /** 某一站的表情包；没注册过返回 [com.yanchi.music.data.social.NoEmotes]，界面不用判空 */
    fun emote(id: String): com.yanchi.music.data.social.EmoteSource =
        emoteSources[id] ?: com.yanchi.music.data.social.NoEmotes

    fun emotes(): List<com.yanchi.music.data.social.EmoteSource> = emoteSources.values.toList()

    /** 把各站表情包都备一份（视频流/评论首次打开时调一次），单站失败不影响别人 */
    suspend fun warmEmotes(ctx: android.content.Context, scope: kotlinx.coroutines.CoroutineScope) {
        for (e in emotes()) {
            runCatching { e.ensure(ctx, scope) }.onFailure {
                com.yanchi.music.core.log.YLog.w("emote", "表情包预热失败 ${e.id}：${it.javaClass.simpleName} ${it.message}")
            }
        }
    }

    /** 各站表情包版本里最大的那个，界面拿它当「该重取了」的信号 */
    fun emoteRev(): Int = emotes().maxOfOrNull { it.rev } ?: 0

    fun register(source: MusicSource) {
        val spec = source.spec
        if (spec.id != source.id || spec.displayName != source.displayName) {
            YLog.w("registry", "源的 spec 与 id/名字 不一致：${source.id} / ${spec.id} / ${spec.displayName}")
        }
        sources[source.id] = source
    }

    fun all(): List<MusicSource> = sources.values.toList()

    /**
     * 把一份声明式配置直接装配成源并注册（「导入源配置」用）。
     * 装配方式归 data 层，界面只交配置文本。
     */
    fun registerDeclared(cfg: com.yanchi.music.data.source.decl.SourceConfig) {
        register(com.yanchi.music.data.source.decl.DeclarativeSource(cfg))
    }

    /** 在线音源，不含本地文件源（本地不参与「几个源一起搜」的统计） */
    fun online(): List<MusicSource> = sources.values.filter { !it.localFile }

    fun byId(id: String): MusicSource? = sources[id]

    fun default(): MusicSource = sources.values.first()

    /** 全部属于某一类的源（不看开关），本地源不参与 */
    fun ofKind(kind: MediaKind): List<MusicSource> =
        sources.values.filter { !it.localFile && kind in it.kinds }

    /** 属于某一类、并且没被用户在「内容源」里关掉的源 */
    fun enabled(kind: MediaKind): List<MusicSource> =
        ofKind(kind).filter { SourceToggle.isEnabled(it.id) }

    /**
     * 搜索歌曲用的源：音频类，且不是纯听书 / 纯电台站。
     * 喜马拉雅按「有声书」归，不混进搜歌结果。
     */
    fun enabledSongSources(): List<MusicSource> =
        enabled(MediaKind.AUDIO).filter { MediaKind.AUDIOBOOK !in it.kinds && MediaKind.RADIO !in it.kinds }

    /**
     * 主业是音乐的源（不接视频/听书/电台）。
     * 与 [enabledSongSources] 的区别：后者是「搜索时该问谁」（B 站也能搜到歌），
     * 这里是「谁算音乐站」（音乐主力候选、热歌榜、推荐池只有它们有资格）。
     */
    fun enabledMusicSites(): List<MusicSource> = enabledSongSources().filter { it.isMusicSite }

    /** 槽位 → 数据层的类。MV 和视频在数据层都是 VIDEO，只是配置上分开存 */
    fun kindOf(slot: SourceSlot): MediaKind = when (slot) {
        SourceSlot.MUSIC -> MediaKind.AUDIO
        SourceSlot.VIDEO, SourceSlot.MV -> MediaKind.VIDEO
        SourceSlot.AUDIOBOOK -> MediaKind.AUDIOBOOK
        SourceSlot.RADIO -> MediaKind.RADIO
        // 直播不落媒体类：直播源不是 MusicSource，这条分支只为 when 穷尽，实际不会被调用
        SourceSlot.LIVE -> MediaKind.VIDEO
    }

    /** 某个槽位可选的源（不看开关，给设置页列候选） */
    fun candidates(slot: SourceSlot): List<MusicSource> = when (slot) {
        // 直播候选走 allLives()，不是一个类型，这里返回空，界面用自己的分支渲染
        SourceSlot.LIVE -> emptyList()
        SourceSlot.MUSIC -> ofKind(MediaKind.AUDIO)
            .filter { MediaKind.AUDIOBOOK !in it.kinds && MediaKind.RADIO !in it.kinds && it.isMusicSite }
            // 按优先级排，不按注册顺序：注册顺序会让 B 站这种「顺带能搜歌」的视频源
            // 排在酷狗/QQ 前面，用户选音乐主力时第一眼看到的是一堆视频站
            .sortedBy { priority(it.id) }
        else -> ofKind(kindOf(slot))
    }

    /**
     * 槽位当前的主力源。
     *
     * 三级回退：用户指定的那个（在这一类里、且没被关掉）→ 同类里优先级最高的 → null。
     * 配置指向一个被删掉/被关掉的源时不能让这类内容整体空掉。
     */
    fun primary(slot: SourceSlot): MusicSource? {
        // 直播槽没有 MusicSource 主力源，走 lives() 自己的排序
        if (slot == SourceSlot.LIVE) return null
        // 音乐槽的池子用「音乐站」：用 enabledSongSources() 会把 B 站也算成合法主力源
        val pool = if (slot == SourceSlot.MUSIC) enabledMusicSites() else enabled(kindOf(slot))
        if (pool.isEmpty()) return null
        val want = PrimarySource.of(slot)
        // 兜底按优先级挑而不是 `pool.first()`：那是注册顺序，默认的酷狗被关掉时会掉到 B 站头上
        return pool.firstOrNull { it.id == want } ?: pool.minByOrNull { priority(it.id) }
    }

    /** 把某个槽位的主力源排到最前，其余保持原序 */
    fun primaryFirst(slot: SourceSlot, list: List<MusicSource>): List<MusicSource> {
        val want = primary(slot)?.id ?: PrimarySource.of(slot)
        if (list.size < 2 || list.first().id == want) return list
        return list.sortedBy { if (it.id == want) 0 else 1 }
    }

    /**
     * 解析/取源时的优先顺序：用户指定的音乐主力源先试；网易云作为普通源排在第二档；
     * 其余大平台；聚合小站最后。
     */
    fun priority(id: String): Int = when (id) {
        PrimarySource.of(SourceSlot.MUSIC) -> 0
        "netease" -> 1
        "kuwo", "qq", "migu", "kugou", "qianqian" -> 2
        else -> 3
    }

    fun isEnabledKind(id: String, kind: MediaKind): Boolean =
        byId(id)?.let { SourceToggle.isEnabled(id) && kind in it.kinds } == true

    // ===== 视频能力（VideoSource）=====
    //
    // 和 [MusicSource] 分开：`VideoController` 只该问「这个源的视频能力」，不该 `as? BilibiliSource`。

    /** 某个 id 的源当成视频源用；没实现 [VideoSource] 就是 null */
    fun video(id: String): VideoSource? = byId(id) as? VideoSource

    /** 开着的视频源，按注册顺序。视频流首屏就靠它问一圈、合并去重。 */
    fun videos(): List<VideoSource> =
        sources.values.filterIsInstance<VideoSource>().filter { SourceToggle.isEnabled(it.id) }

    // ===== 直播能力（LiveSource）=====
    //
    // 直播源**不进 [sources]**：它们不是 MusicSource，塞进来会变成「能往热歌池交歌」。
    // 开关仍然按 id 复用（B 站关掉，它的直播间和视频一起消失）。

    private val liveSources = LinkedHashMap<String, com.yanchi.music.data.source.LiveSource>()

    fun registerLive(source: com.yanchi.music.data.source.LiveSource) {
        liveSources[source.id] = source
    }

    /** 某个 id 的直播源；没注册就是 null */
    fun live(id: String): com.yanchi.music.data.source.LiveSource? = liveSources[id]

    /**
     * 界面上的来源短名，一处查全：音乐/视频源 → `displayName`，直播源 → `liveName`。
     * 界面只调这一个函数，新接源不用回来加分支（漏了就会露出裸 id）。
     */
    fun label(id: String): String = when {
        id.isBlank() -> "未知"
        id == "local" -> "本地"
        else -> byId(id)?.displayName?.ifBlank { null }
            ?: liveSources[id]?.liveName?.ifBlank { null }
            ?: id
    }

    /**
     * 开着的直播源，主力源排第一，其余保持注册顺序。
     * 内容源页把「直播」也做成一类主力源，选完要立刻影响推荐流与分区的取源顺序。
     */
    fun lives(): List<com.yanchi.music.data.source.LiveSource> {
        val want = PrimarySource.of(SourceSlot.LIVE)
        return liveSources.values.filter { SourceToggle.isEnabled(it.id) }
            .sortedBy { if (it.id == want) 0 else 1 }
    }

    /** 全部注册的直播源（不看开关），内容源页选主力源时要把关掉的也列出来 */
    fun allLives(): List<com.yanchi.music.data.source.LiveSource> =
        liveSources.values.toList()
}
