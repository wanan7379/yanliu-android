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
     * 源的元信息（名字、分组、类别、对照的 musicdl 类名、探测地址、有没有登录项）。
     * 默认只用 id/displayName/kinds 兜底；认真接的源在实现里覆盖成完整的 [SourceSpec]，
     * 这样别处（内容源列表、未接入清单、登录对照）不用再各存一份。
     */
    val spec: SourceSpec get() = SourceSpec(id = id, displayName = displayName, kinds = kinds)

    /**
     * 这个源提供哪几类内容。默认只当音频源；
     * 视频站、听书站、电台站各自在实现里覆盖，调用方不再按 id 硬猜。
     */
    val kinds: Set<MediaKind> get() = setOf(MediaKind.AUDIO)

    /**
     * 队列不够长时，允不允许「按同一个源的同一个歌手再搜一批」来补歌。
     *
     * 以前这条规则写死在播放层：`if (srcId != "netease" && ...)` —— 播放层认源名，
     * 接一个新源就得回播放层加判断。现在它是源自己的属性，默认允许，网易云关掉
     * （它的搜索对同歌手召回太杂，补进来的一半不是同一个人）。
     */
    val topUpByArtist: Boolean get() = true

    /**
     * 这个源的**主业**是哪一类——它首先是干什么的。
     *
     * `kinds` 回答「能不能」，这里回答「是不是」。B 站 `kinds` 同时含 AUDIO 与 VIDEO：
     * 它确实能搜到歌，但它是个视频站。以前两件事混在一个集合里，结果是
     * 「音乐主力源可以选 B 站」「热歌池会掺进 B 站的音频条目」。
     *
     * 默认推导：一源多类时，含 VIDEO 就当视频站（B 站、抖音这类顺带出音频的），
     * 否则取第一个声明的类。真正想申明别的口径的源可以覆写。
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
     * 这个源在该分类下能给的「专辑 / 频道 / 主播」卡；默认没有，不支持的源返回空。
     *
     * `page` 从 0 起。卡片以前没有分页参数，等于「这一类永远只有第一屏」——
     * 中间层要按页补量时只能重复拿同一批，去重后补不出东西。默认 0 让老实现不用改签名以外的任何东西。
     */
    suspend fun albumCards(kind: MediaKind, keyword: String, size: Int = 6, page: Int = 0): List<AlbumHit> = emptyList()

    /** 歌手卡：只有音频站有，默认没有。`page` 从 0 起，理由同 [albumCards] */
    suspend fun artistCards(keyword: String, size: Int = 6, page: Int = 0): List<ArtistHit> = emptyList()

    /**
     * 视频 / MV 搜索。`page` 从 0 起，每页 [size] 条。
     *
     * 以前视频和 MV 这两类不在源的契约里：`SearchController` 直接 `bili.searchMvs()` +
     * `DouyinSocial.searchVideos()`，合并、去重、翻页各写一份。现在收进接口，
     * 中间层才能像对待歌曲一样对待视频——主力源先给、备用源补量、失败收敛。
     *
     * 默认空 = 这个源不是视频站。只给一页的源（比如签名跟关键词绑死的抖音）
     * 第 0 页之后返回空即可，中间层会把它当「到底」。
     */
    suspend fun videoSearch(
        keyword: String,
        page: Int = 0,
        size: Int = 12,
        /**
         * 要不要把范围收成「音乐视频」。
         *
         * 搜索页的「视频」和「MV」是两个 tab：前者是「这个词的普通视频」，后者是「这个词的 MV」。
         * 以前这件事靠调用方传 `appendMvSuffix` 给 B 站，中间层接管后变成了槽位语义——
         * `SourceSlot.MV` 就是 mvOnly，界面不用知道 B 站会往关键词后面补什么。
         */
        mvOnly: Boolean = false,
    ): List<MvItem> = emptyList()

    /**
     * 发现页「MV / 视频」这一栏的默认流（榜单式，可按页续接）。
     *
     * 和 [videoSearch] 分工：那边回答「搜这个词有什么」，这边回答「这一栏现在有什么」。
     * **不是**短视频的上下滑推荐池——那是我行我素的「每次进来换一批」，没有页码语义。
     * 默认空 = 这个源没有这一栏。
     */
    suspend fun mvFeed(page: Int = 0, size: Int = 20): List<MvItem> = emptyList()

    /**
     * 音乐人页：热门歌曲 + 简介 + 专辑（通常两次请求）。
     *
     * 以前这一页是 `MusicViewModel` 直接抓 `NeteaseSource.artistDetail` —— 界面认识具体源，
     * 于是「音乐人页只有网易云能开，网易云关掉就空白」，而酷狗这类免登录就能给的源反而没机会。
     * 现在能力落在接口上：谁能给谁实现，UI 按优先级问一圈。
     *
     * 默认 null = 这个源没有这一页，调用方继续问下一个。
     */
    suspend fun artistDetail(artistId: String): ArtistDetail? = null

    /**
     * 专辑 / 主播 / 频道 / 听书专辑的详情（展开成曲目列表）。
     *
     * 以前 UI 里是按 `sourceId` 硬分派到 5 个手写源（"lizhi" -> hostDetail 等），
     * 每加一个种类就得改一次界面。现在由源自己回答「这个 id 我能不能展开」，
     * 声明式源也能靠配置吃下这一层，主播/电台才不只是「另一类负担」。
     */
    suspend fun albumDetail(id: String): AlbumDetail? = null

    /**
     * 发现页「换一批」：这一类内容的默认流。
     *
     * 很多站没有榜单接口（荔枝就没有全站主播榜），只能拿一批真实热词轮流搜、把结果去重。
     * 这段以前写死在 `LizhiSource.hostFeed` 里，现在归到源接口上：有就有，没有就空着。
     */
    suspend fun albumFeed(kind: MediaKind, page: Int, size: Int = 12): List<AlbumHit> =
        albumCards(kind, "", size)

    suspend fun search(keyword: String, page: Int = 0, size: Int = 20): List<Song>

    /**
     * 内容源页「测一下」：**没有可搜关键词**的源自己给一套试法。
     *
     * 返回 `null` = 走通用探针（拿 `spec.probeKeyword` 或按类别默认词真搜一次，看回了几条）；
     * 返回非空字符串 = 本源自定义的结论，界面直接显示。
     *
     * 抖音属于后者：它不是搜索源，拿「周杰伦 晴天」去问永远是 0 条，
     * 界面就会把「不支持按关键词搜」写成「✓ 通但 0 条」——等于把结论说反了。
     * 它该做的是让页面现签一次 feed，看条目数。
     */
    suspend fun selfProbe(budgetMs: Long): String? = null

    /**
     * 「全部测一下」这一轮里要不要带上它。默认带。
     *
     * 有源在批量实测里代价太大：抖音每测一次要起隐藏 WebView 现签 10–20 秒，
     * 37 个源排队时会占住身份池、把整轮拖到十几分钟。它有自己的「试一下」按钮，
     * 按需跑就行。以前这个判断是界面里的 `filter { it.id != "soda" }`。
     */
    val probeInBatch: Boolean get() = true

    /**
     * 能不能「试一下」。默认能。
     *
     * 本地文件不能：它不是网络源，拿「周杰伦 晴天」去本地库搜当然是 0 条，
     * 界面上就成了「✓ 通但 0 条」——一句既没信息量、又容易让人以为本地库坏了的话。
     * 以前这是界面里的 `if (src.id != "local")`。
     */
    val canProbe: Boolean get() = true

    /**
     * 这个源是不是「手机里的文件」，不是网络站。默认不是。
     *
     * 播放层用它判断「本地曲没有音质档位，切档只改设置、不重载」；
     * 以前那里写的是 `if (cur.sourceId == "local")`，播放层认识了源名。
     */
    val localFile: Boolean get() = false

    /**
     * 这个源自己站内没有账号，取流要借另一个源的登录态（夸克分享站就是借 `"quark"`）。
     * `null` = 用自己的账号，或者真的免登录。
     *
     * 以前界面为了读这一条写了 `(src as? DeclarativeSource)?.needsLoginSourceId`——
     * 界面认具体源实现类，所以只有声明式源能借登录态这件事就漏进了 UI。
     */
    val loginViaSource: String? get() = null

    /**
     * 内容源列表里这个源那行「一句话状态」。默认 `null` = 界面用通用模板
     * （按登录态说实话：已登录 · 直链实时解析 / 登录已过期 / 需登录才能取流…）。
     *
     * 有的源套不了通用模板：抖音没有关键词搜索、懒人听书只有登录后才有得搜，
     * 写成「直链实时解析」会让人以为它们能当普通音源用。这类文案归源自己说，
     * 界面不必再用 `when (src.id)` 记住一串源名。
     */
    fun statusLine(state: com.yanchi.music.core.auth.AuthProbe.State): String? = null

    /**
     * 取可播放直链。直链带时效签名，所以每次播放前都要现解析，不能缓存 URL。
     * @return null 表示该曲目在当前条件下不可用（版权/VIP/接口失效）
     */
    suspend fun resolveStream(song: Song, preferred: Quality = Quality.EXHIGH): StreamInfo?

    suspend fun lyric(song: Song): String?

    /**
     * 歌词 + 译文（原文 LRC, 译文 LRC?）。
     *
     * 有翻译版的源（网易云 `tlyric`、QQ 的翻译 LRC）覆盖它；其余源什么都不用改，
     * 默认就拿 [lyric] 的原文、译文为 null。界面按「原文主行 + 译文次行」渲染。
     */
    suspend fun lyricPair(song: Song): Pair<String, String?>? = lyric(song)?.let { it to null }

    /**
     * 列表里没带封面的源（音乐库这类要按 pic_id 现问的），播放前来补一张。
     * 默认 null，表示该源自己也不提供封面。
     */
    suspend fun cover(song: Song): String? = null

    /** 搜索结果缺时长时补一次（咪咕列表不带时长，得单独查详情）。不支持就返回 null */
    suspend fun enrichDuration(song: Song): Long? = null

    /** 可尝试的音质档位，用于 UI 展示「能拿到什么」 */
    fun supportedQualities(): List<Quality>

    /**
     * 这个源自己能提供的「榜」。
     *
     * 热歌与推荐以前只有网易云一家能贡献（写死在 `HotSongs` / `Recommend` 里），
     * 现在由各源自己申报：声明式源在配置里写 `charts` 段，手写源在实现里返回。
     * 默认空 = 这个源没有榜，聚合时跳过。
     */
    suspend fun charts(): List<ChartBrief> = emptyList()

    /**
     * 拉某个榜的前 [limit] 首。
     *
     * 拿不到就返回空，不要抛：一个源挂了不该让「热歌」整块变空。
     * 返回的 `Song.sourceId` 必须是本源 id——这些歌会被混进队列，播放时按它分派取流。
     */
    suspend fun chartSongs(chartId: String, limit: Int = 30): List<Song> = emptyList()
}

object SourceRegistry {
    private val sources = linkedMapOf<String, MusicSource>()

    /**
     * 表情包能力注册表（[com.yanchi.music.data.social.EmoteSource]）。
     *
     * 和 [sources] 分开：表情包不是音乐源，不参与「几个源一起搜」「主力源」那套统计，
     * 但它同样**只由注册表对外**，界面写 `SourceRegistry.emote(platform)` 就够了，
     * 不再 `if (platform == "douyin") DouyinEmotes... else EmotePacks...`。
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
     *
     * 以前界面自己 `SourceRegistry.register(DeclarativeSource(cfg))`——
     * 界面认识具体源实现类，所以只要装配方式一变，界面跟着编译不过。
     * 现在界面只交配置文本，怎么装配是 data 层的事。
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
     * 喜马拉雅按「有声书」归，不再混进搜歌结果（以前是靠 id 黑名单排掉的）。
     */
    fun enabledSongSources(): List<MusicSource> =
        enabled(MediaKind.AUDIO).filter { MediaKind.AUDIOBOOK !in it.kinds && MediaKind.RADIO !in it.kinds }

    /**
     * 主业是音乐的源（不接视频/听书/电台）。
     *
     * 和 [enabledSongSources] 的区别：后者是「搜索时该问谁」（B 站也能搜到歌，搜歌范围不该缩水），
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
            // 排在酷狗/QQ 前面，用户来选音乐主力时第一眼看到的是一堆视频站
            .sortedBy { priority(it.id) }
        else -> ofKind(kindOf(slot))
    }

    /**
     * 槽位当前的主力源。
     *
     * 三级回退：用户指定的那个（在这一类里、且没被关掉）→ 同类第一个开着的 → null。
     * 配置指向一个被删掉/被关掉的源时不能让这类内容整体空掉，所以一定要有后面的兜底。
     */
    fun primary(slot: SourceSlot): MusicSource? {
        // 直播槽没有 MusicSource 主力源，走 lives() 自己的排序
        if (slot == SourceSlot.LIVE) return null
        // 音乐槽的池子用「音乐站」：以前是 enabledSongSources()，B 站也在里面，
        // 于是「音乐主力源 = B站」能被判为合法，热歌池也跟着掺进 B 站的音频
        val pool = if (slot == SourceSlot.MUSIC) enabledMusicSites() else enabled(kindOf(slot))
        if (pool.isEmpty()) return null
        val want = PrimarySource.of(slot)
        // 兜底也要按优先级挑，不能 `pool.first()`：那是注册顺序，会掉到 B 站这种视频源头上
        // ——真机上就出现过「音乐主力源显示 B 站」，因为默认的酷狗被用户关掉了。
        return pool.firstOrNull { it.id == want } ?: pool.minByOrNull { priority(it.id) }
    }

    /** 把某个槽位的主力源排到最前，其余保持原序 */
    fun primaryFirst(slot: SourceSlot, list: List<MusicSource>): List<MusicSource> {
        val want = primary(slot)?.id ?: PrimarySource.of(slot)
        if (list.size < 2 || list.first().id == want) return list
        return list.sortedBy { if (it.id == want) 0 else 1 }
    }

    /**
     * 解析/取源时的优先顺序：**用户指定的音乐主力源**先试；网易云作为普通源排在第二档；
     * 其余大平台；聚合小站最后。
     *
     * 以前这里是 `"netease" -> 0` 写死的——用户已经明确要求网易云降级，不再无条件排第一。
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
    // 和 [MusicSource] 分开：`VideoController` 只该问「这个源的视频能力」，
    // 不该 `as? BilibiliSource`。以前控制器拿着 B 站实现直接调 `pages`/`danmaku`，
    // 抖音那边又是静态 `DouyinSocial.comments`，两套写法两处维护。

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
     * 界面上的来源短名。**一处查全**：音乐/视频源 -> `displayName`，直播源 -> `liveName`。
     *
     * 以前 UI 里自己写 `when (id) { "douyin" -> "抖音"; "bilibili" -> "B站" }` ——
     * 那等于让界面认源：新接一个源就得回来加一行，接漏了界面上就露出裸 id。
     * 这条兜底归注册表，界面只调这一个函数。
     */
    fun label(id: String): String = when {
        id.isBlank() -> "未知"
        id == "local" -> "本地"
        else -> byId(id)?.displayName?.ifBlank { null }
            ?: liveSources[id]?.liveName?.ifBlank { null }
            ?: id
    }

    /**
     * 开着的直播源，**主力源排第一**，其余保持注册顺序。
     *
     * 和音乐那套 `primaryFirst` 一个意思：内容源页把「直播」也做成一类主力源了，
     * 选完要立刻影响推荐流和分区的取源顺序，不然那个选项等于没生效。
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
