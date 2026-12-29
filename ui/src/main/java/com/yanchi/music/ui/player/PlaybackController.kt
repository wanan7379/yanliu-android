package com.yanchi.music.ui.player

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.media3.session.MediaController
import com.yanchi.music.core.log.YLog
import com.yanchi.music.core.lyrics.LrcParser
import com.yanchi.music.data.local.LocalLibrary
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.ResolveFailReason
import com.yanchi.music.data.model.ResolveFailure
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import com.yanchi.music.player.PlayQueueState
import com.yanchi.music.player.PlayerHolder
import com.yanchi.music.ui.HotState
import com.yanchi.music.ui.Notice
import com.yanchi.music.ui.NoticeKind
import com.yanchi.music.ui.UiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 播放域：队列 / 取流 / ticker / 歌词 / 音质 / 播放模式。
 *
 * 从 MusicViewModel 整块搬出来的第二刀（第一刀是视频域、搜索域）。搬的时候只做四件事：
 * 1. 状态读写走注入的 read() / write()，状态仍然只有 UiState 一份；
 * 2. viewModelScope → 注入的 scope，生命周期仍跟 ViewModel；
 * 3. getApplication() → 注入的 app()，Controller 不持有 Application 本身；
 * 4. 队列补料要的「当前范围的活动源」通过 activeSources() 注入，不自己再算一遍。
 *
 * 这里不允许出现「自己维护一份播放状态」的字段：位置、时长、播放态只有播放器一份，
 * ticker 每 500ms 采一次写回 UiState。
 */
class PlaybackController(
    private val scope: CoroutineScope,
    private val read: () -> UiState,
    private val write: ((UiState) -> UiState) -> Unit,
    private val app: () -> Application,
    private val activeSources: (UiState) -> List<MusicSource>,
) {

    internal var controller: MediaController? = null
    private var ticker: Job? = null
    private var lyricJob: Job? = null

    /** 取流编排（缓存 / 换源 / 跨源 / 失败分层）都在 StreamResolver 里 */
    private val resolver = com.yanchi.music.data.stream.StreamResolver(
        sourcesProvider = { SourceRegistry.all() },
        qualityProvider = { read().quality },
        forcedFirstProvider = { forcedFirst },
        clearForcedFirst = { forcedFirst = null },
    )

    private var hotJob: Job? = null
    private var extending = false

    /** 用户在失败提示里点了「换个源」：下一轮先从这个源开始找同款 */
    private var forcedFirst: String? = null

    /** 本轮已经替他试过的源，避免「换个源」在两家里来回踢皮球 */
    private var swapTried: MutableSet<String> = mutableSetOf()

    private var seekAfterReload: Long = -1L
    private var seekGraceUntil: Long = 0L

    /** 刚发出的 seek 目标；播放器还没真的挪过去之前，别用旧位置把 UI 打回去 */
    private var pendingSeek: Long = -1L
    private var pendingSeekAt: Long = 0L

    /** 视频域拿到播放器要抢先停音乐，只暴露这一个口 */
    fun pause() {
        controller?.pause()
    }

    // ==== 队列与入口 ====

    /** 按给定列表当队列播放（专辑页 / 歌单页用，不把搜索结果的队列搅进来） */
    fun playFrom(list: List<Song>, song: Song, title: String? = null, cover: String? = null) {
        if (list.isEmpty()) {
            play(song)
            return
        }
        val idx = list.indexOfFirst { it.sourceId == song.sourceId && it.id == song.id }.coerceAtLeast(0)
        setQueueMeta(title, cover)
        load(list, idx)
    }

    /** 播放全部 */
    fun playAll(list: List<Song>, title: String? = null, cover: String? = null) {
        if (list.isNotEmpty()) {
            setQueueMeta(title, cover)
            load(list, 0)
        }
    }

    /** 随机播放：先打散再从头放 */
    fun shuffleAll(list: List<Song>, title: String? = null, cover: String? = null) {
        if (list.isNotEmpty()) {
            setQueueMeta(title, cover)
            load(list.shuffled(), 0)
        }
    }

    /** 记录队列出处（专辑名/封面、歌单名/封面）。为 null 表示回到「单曲/搜索结果」 */
    fun setQueueMeta(title: String?, cover: String?) {
        val s = read()
        if (s.queueTitle == title && s.queueCover == cover) return
        write { it.copy(queueTitle = title, queueCover = cover) }
    }

    /** 搜索结果即播放队列，点哪首从哪首开始，上一首/下一首在队列内走 */
    fun play(song: Song) {
        // 懒人听书的搜索结果一条就是「一本书」，本身没有可播的音频：
        // 点它等于点进这本书的目录（章节页），而不是硬拉一次注定失败的取流
        if (song.extra == "book") {
            openBook(song)
            return
        }
        // 从搜索/榜单点播时按源自己声明的分类补一个类型；
        // 一个源同时属于多类时（蜻蜓：有声书 + 电台）保留当前上下文，不抢用户正在看的那一栏
        val kinds = SourceRegistry.byId(song.sourceId)?.kinds.orEmpty()
        val kind = when {
            kinds.size == 1 && MediaKind.VIDEO in kinds -> MediaKind.VIDEO
            kinds.size == 1 && MediaKind.RADIO in kinds -> MediaKind.RADIO
            kinds.size == 1 && MediaKind.AUDIOBOOK in kinds -> MediaKind.AUDIOBOOK
            else -> read().queueKind
        }
        write { it.copy(queueKind = kind) }
        val s = read()
        val list = s.results.takeIf { it.isNotEmpty() } ?: listOf(song)
        val idx = list.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: 0
        // 从搜索结果点播就不再是「某张专辑在播」，封面回到单曲自己
        setQueueMeta(null, null)
        load(list, idx)
    }

    /**
     * 懒人听书一条搜索结果其实是一本书：交给外面打开专辑页。
     * 播放域不直接改专辑详情状态，所以这里只回调出去。
     */
    private var openBookHandler: ((Song) -> Unit)? = null

    internal fun bindOpenBook(handler: (Song) -> Unit) {
        openBookHandler = handler
    }

    private fun openBook(song: Song) {
        openBookHandler?.invoke(song)
    }

    /**
     * 电台架里的「直播频率」不是频道专辑：点它没有节目单可进，直接开播这一路直播流。
     * （实测蜻蜓 /ajax 那些频道详情接口对 radioId 全 404，以前就卡在这）
     *
     * 哪个源、署名写什么，都从参数进来 —— 以前写死 `sourceId = "qingting"` + `"蜻蜓FM 直播"`，
     * 界面换一家电台源，播放器还在报蜻蜓。
     */
    fun playLiveRadio(sourceId: String, radioId: String, name: String, cover: String?) {
        val song = Song(
            id = "live:$radioId",
            sourceId = sourceId,
            title = name,
            artist = com.yanchi.music.data.discover.ShelfHub.stationLabel(sourceId),
            album = "",
            coverUrl = cover,
            durationMs = 0L,
            extra = "live:$radioId",
        )
        write { it.copy(queueKind = MediaKind.RADIO, notice = null) }
        setQueueMeta(null, null)
        load(listOf(song), 0)
        // 点电台就该直接进播放页：以前只出声不换页，看着像“没反应”
        expandPlayer(true)
    }

    /** 「下一首」按钮：插到当前曲目后面，不打断正在放的这首 */
    fun enqueueNext(song: Song) {
        val s = read()
        if (s.queue.isEmpty()) {
            load(listOf(song), 0)
            return
        }
        val at = (s.queueIndex + 1).coerceIn(0, s.queue.size)
        val newQueue = s.queue.toMutableList().also { it.add(at, song) }
        write { it.copy(queue = newQueue) }
        PlayQueueState.update(newQueue, s.queueIndex, next = { next() }, prev = { prev() })
        YLog.i("queue", "插入下一首「${song.title}」@ $at")
    }

    /** 本地列表点第 index 首，队列就是整个本地列表 */
    fun playLocalAt(index: Int) {
        val list = read().localSongs
        if (index in list.indices) load(list, index)
    }

    /** 从系统「打开音频」进来的单个文件 */
    fun playLocalUri(uri: Uri) {
        scope.launch {
            val ctx: Context = app()
            val song = LocalLibrary.songFromUri(ctx, uri) ?: run {
                write { it.copy(notice = Notice(NoticeKind.Schema, "这个文件读不出来")) }
                return@launch
            }
            write { it.copy(localPermission = LocalLibrary.hasPermission(ctx)) }
            load(listOf(song), 0)
        }
    }

    fun playInQueue(index: Int) {
        val s = read()
        if (index in s.queue.indices) load(s.queue, index)
    }

    /** 听歌模式：把模式名当关键词，按源搜一队歌整队换掉，从第一首开播。 */
    fun playMode(mode: String) {
        scope.launch {
            val active = activeSources(read())
            var list: List<Song> = emptyList()
            var usedSource = ""
            for (src in active.sortedBy { SourceRegistry.priority(it.id) }) {
                val r = runCatching { src.search(mode, size = 20) }.getOrNull().orEmpty()
                if (r.isNotEmpty()) {
                    list = r
                    usedSource = src.id
                    break
                }
            }
            if (list.isEmpty()) {
                write { it.copy(notice = Notice(NoticeKind.Info, "「$mode」这个模式没搜到歌，换一个试试")) }
                YLog.w("mode", "模式「$mode」所有源都没结果")
                return@launch
            }
            YLog.i("mode", "模式「$mode」-> $usedSource ${list.size} 首")
            setQueueMeta("「$mode」", null)
            write { it.copy(queueKind = MediaKind.AUDIO, notice = null) }
            load(list, 0)
        }
    }

    // ==== 上一首 / 下一首 ====

    fun next() {
        val s = read()
        if (s.queue.isEmpty()) return
        val target = if (s.repeatMode == 2) randomOtherIndex(s.queue.size, s.queueIndex)
        else s.queueIndex + 1
        if (target in s.queue.indices) {
            load(s.queue, target)
            return
        }
        // 到队尾了不是停住，补一批推荐接着播
        extendThenPlay()
    }

    fun prev() {
        val s = read()
        if (s.queue.isEmpty()) return
        val target = if (s.repeatMode == 2) randomOtherIndex(s.queue.size, s.queueIndex)
        else s.queueIndex - 1
        if (target in s.queue.indices) load(s.queue, target)
    }

    /** 随机模式下「下一首」要真的换一首，不能原地重复 */
    private fun randomOtherIndex(size: Int, current: Int): Int {
        if (size <= 1) return current
        var i = current
        while (i == current) i = kotlin.random.Random.nextInt(size)
        return i
    }

    // ==== 队列补料 ====

    /** 队列只剩 6 首以内就顺手补一批推荐（去重），顺序播放不断档 */
    private fun maybeExtendQueue() {
        if (extending) return
        val s = read()
        // 直播电台是无限长的流，没有“下一首”这回事；补进去的歌只会把队列撑成 50 首。
        // 必须看「队列里正在放的那一首」，不能看 state.current：load() 是在切歌前
        // 就把 queue 换掉的，这一刻 current 还是上一首，于是直播照样被补成 50 首。
        val playingNow = s.queue.getOrNull(s.queueIndex)
        if (playingNow?.extra?.startsWith("live:") == true) return
        if (s.current?.extra?.startsWith("live:") == true) return
        if (s.queue.isEmpty() || s.queueIndex < 0) return
        if (s.queue.size - s.queueIndex > 6) return
        extending = true
        scope.launch {
            val have = read().queue.map { it.id }.toSet()
            val add = freshSongs(have, read().current)
            extending = false
            val st = read()
            if (add.isEmpty() || st.queue.isEmpty()) return@launch
            val newQueue = st.queue + add
            write { it.copy(queue = newQueue) }
            PlayQueueState.update(newQueue, st.queueIndex, next = { next() }, prev = { prev() })
            YLog.i("queue", "队列补 ${add.size} 首（推荐池 + 同源），共 ${newQueue.size} 首")
        }
    }

    /**
     * 补队列用的候选池。两条腿：
     *  1. 网易云推荐池（新歌 + 随机榜单），对所有源都当兜底口味池用；
     *  2. 队列本身是别的源铺的（酷我、咪咕、B 站…）时，再用**同一个源**按当前这首的歌手搜一手，
     *     补回来的歌和当前这首同源同口味，解析链路也省事。
     */
    private suspend fun freshSongs(exclude: Set<String>, seed: Song? = null): List<Song> {
        val got = LinkedHashSet<String>()
        val out = mutableListOf<Song>()
        repeat(4) {
            if (out.size >= 8) return out
            com.yanchi.music.data.discover.Recommend.load(20).forEach { s ->
                if (s.id !in exclude && got.add(s.id)) out.add(s)
            }
        }
        if (out.size < 8) {
            val cur = seed ?: read().current
            val srcId = cur?.sourceId
            val src = srcId?.let { SourceRegistry.byId(it) }
            val key = cur?.artist
                ?.split(",", "、", "/", "&")
                ?.firstOrNull()?.trim().orEmpty()
            // 「谁不做同源补歌」是源自己的属性（MusicSource.topUpByArtist），不是播放层记源名
            if (src != null && src.topUpByArtist && key.isNotEmpty()) {
                val more = runCatching { src.search(key, 0, 30) }.getOrDefault(emptyList())
                var taken = 0
                more.forEach { song ->
                    if (out.size < 8 && song.id !in exclude && got.add(song.id)) {
                        out.add(song); taken++
                    }
                }
                YLog.i("queue", "同源补充：${src.displayName} 搜「$key」得 ${more.size} 首，取 $taken 首")
            }
        }
        if (out.isEmpty()) YLog.w("queue", "推荐池与同源搜索都和队列重复，先不补")
        return out.take(8)
    }

    /** 播到最后一首：补一批推荐，成功就直接接着播新补的第一首 */
    private fun extendThenPlay() {
        if (extending) return
        val s = read()
        if (s.current?.extra?.startsWith("live:") == true) {
            YLog.i("queue", "直播电台不补队列，停在当前这一路")
            return
        }
        extending = true
        scope.launch {
            val have = read().queue.map { it.id }.toSet()
            val add = freshSongs(have, read().current)
            extending = false
            val st = read()
            if (add.isEmpty()) {
                YLog.w("queue", "队尾补推荐没拿到新歌，停在最后一首")
                return@launch
            }
            val newQueue = st.queue + add
            YLog.i("queue", "队尾补 ${add.size} 首（推荐池 + 同源），接着播")
            load(newQueue, (st.queueIndex + 1).coerceIn(0, newQueue.size - 1))
        }
    }

    // ==== 热歌首屏 ====

    /**
     * 进音乐页时自动铺一份热歌榜并开播。
     * 只在这种情况下动手：播放台是空的、没有正在拉的请求、上一轮不是失败态。
     */
    fun ensureHotQueue() {
        if (hotJob?.isActive == true) return
        val s = read()
        if (s.current != null || s.queue.isNotEmpty()) return
        if (s.hotState == HotState.Failed) return
        hotJob = scope.launch {
            // 判断依据是「音乐主力源还在不在」，不是「网易云有没有开」。
            // 网易云已经降级成普通源：用户把它关掉是合法操作，首页该改用主力源出歌，
            // 而不是弹一张「去打开网易云」的卡片逼人把它开回来。
            val musicSource = com.yanchi.music.data.source.SourceRegistry
                .primary(com.yanchi.music.core.source.SourceSlot.MUSIC)
            if (musicSource == null) {
                YLog.w("hot", "音乐类一个源都没开，不铺热歌")
                write { it.copy(hotState = HotState.SourceOff) }
                return@launch
            }
            write { it.copy(hotState = HotState.Loading) }
            val hit = com.yanchi.music.data.discover.HotSongs.load(app())
            if (hit == null || hit.songs.isEmpty()) {
                YLog.w("hot", "音乐页热歌没拉到")
                write { it.copy(hotState = HotState.Failed) }
                return@launch
            }
            write { it.copy(hotState = HotState.Idle) }
            setQueueMeta(hit.title, hit.coverUrl)
            load(hit.songs, 0)
            YLog.i("hot", "音乐页已铺 ${hit.songs.size} 首热歌并开播")
        }
    }

    /** 空态卡片上点重试：把失败标记清掉再拉一次 */
    fun retryHotQueue() {
        write { it.copy(hotState = HotState.Idle) }
        hotJob = null
        ensureHotQueue()
    }

    // ==== 音质 / 播放模式 / 展开 ====

    fun setQuality(q: Quality) {
        // 以前这里只比「用户选的档」：上一次点了无损但源给不出、实际还在标准，
        // 再点一次「无损」就直接 return，界面一点动静都没有——用户只能以为按钮坏了。
        // 现在要「选的档就是已选档、并且实际拿到的也是它」才算没必要动。
        val s0 = read()
        if (q == s0.quality && s0.currentQuality == q) return
        com.yanchi.music.data.local.PlaybackPrefs.setQuality(q)
        write { it.copy(quality = q) }
        YLog.i("player", "切换音质 -> ${q.label}（之前实际 ${s0.currentQuality?.label ?: "-"}）")
        val s = read()
        val cur = s.current ?: return
        // 本地文件没有音质档位，只改设置、不重载。
        // 「是不是本地」问源自己（`MusicSource.localFile`），播放层不再认 "local" 这个名字。
        if (com.yanchi.music.data.source.SourceRegistry.byId(cur.sourceId)?.localFile == true) return
        val durNow = s.durationMs.takeIf { it > 0 } ?: cur.durationMs
        seekAfterReload = if (durNow > 0) s.positionMs.coerceIn(0L, durNow) else s.positionMs
        load(s.queue.ifEmpty { listOf(cur) }, s.queueIndex.coerceAtLeast(0))
    }

    fun cycleRepeatMode() {
        val next = (read().repeatMode + 1) % 3
        write { it.copy(repeatMode = next) }
        YLog.i("player", "播放模式 -> $next（0顺序/1单曲/2随机）")
    }

    fun expandPlayer(expanded: Boolean) = write { it.copy(playerExpanded = expanded) }

    fun togglePlay() {
        val c = controller ?: return
        // 播到结尾后再点播放，必须先回开头，否则播放器停在 ENDED 上不会有任何反应
        if (c.playbackState == androidx.media3.common.Player.STATE_ENDED) {
            c.seekTo(0)
            c.play()
            return
        }
        if (c.isPlaying) c.pause() else c.play()
    }

    fun seekTo(fraction: Float) {
        val c = controller ?: return
        val dur = c.duration.takeIf { it > 0 } ?: read().durationMs
        if (dur > 0) {
            // 这里以前写成 coerceIn(0f, 1f)：毫秒值被当成 fraction 截成 1ms，
            // 于是任何拖动都表现成「从头开始播」—— 就是那个进度条归零的 bug。
            // 另外不能拖到最尾：贴住 duration 会让播放器立刻 ENDED，顺带把队列推进到下一首
            val upper = (dur - 2000L).coerceAtLeast(0L)
            val target = (dur.toDouble() * fraction).toLong().coerceIn(0L, upper)
            seekGraceUntil = System.currentTimeMillis() + 2000L
            YLog.i("player", "seek -> ${target}ms (fraction=${"%.3f".format(fraction)}) c.dur=${c.duration} stateDur=${read().durationMs} songDur=${read().current?.durationMs}")
            // 先把 UI 的时间与进度条挪到目标点，再去驱动播放器：
            // 否则要等下一次 500ms ticker 采样，松手瞬间会看到进度条「弹回原位」再跳过去
            write { it.copy(positionMs = target) }
            pendingSeek = target
            pendingSeekAt = System.currentTimeMillis()
            c.seekTo(target)
        }
    }

    // ==== 取流 + 挂源 ====

    private fun load(queue: List<Song>, index: Int) {
        val song = queue.getOrNull(index) ?: return
        // 换曲/重载时把上一首的 seek 记录全部作废：否则 ticker 会拿旧位置压到新曲上，
        // 表现成「4:43 / 3:57」这种时长越界、进度条直接拉满的怪状态
        pendingSeek = -1L
        pendingSeekAt = 0L
        seekGraceUntil = 0L
        write {
            it.copy(
                resolvingId = song.id,
                notice = null,
                queue = queue,
                queueIndex = index,
            )
        }
        // 同步给 MediaSession 一侧，通知卡才会出现「下一首」，点它走这里的解析链路
        PlayQueueState.update(queue, index, next = { next() }, prev = { prev() })
        // 快播到队尾时提前补推荐，别等到断档才去请求
        maybeExtendQueue()
        scope.launch {
            val (resolved, failures) = resolver.resolve(song)
            if (resolved == null) {
                write {
                    it.copy(
                        resolvingId = null,
                        notice = failureNotice(song, failures),
                    )
                }
                // ticker 在 ENDED 分支退出过，这里要重新拉起来，否则界面时间会冻住
                startTicker()
                return@launch
            }
            val (matchedRaw, info) = resolved
            val ctx: Context = app()
            // 源没给封面时按「歌名 + 歌手」补一张真实封面，补到顺手写回历史
            var matched = matchedRaw
            if (matched.coverUrl.isNullOrBlank()) {
                val own = runCatching {
                    SourceRegistry.byId(matched.sourceId)?.cover(matched)
                }.getOrNull()
                val filled = own ?: runCatching {
                    com.yanchi.music.core.net.CoverResolver.resolve(ctx, matched.title, matched.artist)
                }.getOrNull()
                if (!filled.isNullOrBlank()) {
                    matched = matched.copy(coverUrl = filled)
                    runCatching {
                        com.yanchi.music.data.local.PlayHistory.updateCover(ctx, matched.sourceId, matched.id, filled)
                    }
                } else {
                    YLog.i("cover", "没补到封面 ${matched.title.take(30)} / ${matched.artist.take(20)}")
                }
            }
            val c = withContext(Dispatchers.Main) { PlayerHolder.controller(ctx) }
            controller = c
            // 通知卡要的是本地图：网络 URL 它不会自己去下
            val artwork = com.yanchi.music.core.net.ArtworkCache.ensure(ctx, matched.coverUrl)
            PlayerHolder.play(c, info.url, matched.title, matched.artist, matched.coverUrl, info.headers, artwork)
            // 切音质时保持播放位置，不让用户从头再听。
            // 这里不再比较 id：跨源命中时 matched 的 id 和原曲不同，一比就把续播吞了
            val resumeAt = seekAfterReload
            var resumedPosition = 0L
            if (resumeAt > 0) {
                // 新流的时长可能比旧档短（各档时长不完全一致），必须夹在真实时长里，
                // 否则 seekTo 会越过结尾，界面出现「位置 > 时长」的错乱
                val realDur = c.duration.takeIf { it > 0 } ?: matched.durationMs
                val safe = if (realDur > 0) resumeAt.coerceIn(0L, realDur) else resumeAt
                c.seekTo(safe)
                // ticker 每 500ms 用播放器真实位置覆盖界面，刚换流时真实位置还是 0，
                // 光 seek 会被它立刻盖回 0:00，看起来就是「切个音质歌从头开始了」
                pendingSeek = safe
                pendingSeekAt = System.currentTimeMillis()
                seekAfterReload = -1L
                resumedPosition = safe
            }
            forcedFirst = null
            swapTried.clear()
            write {
                it.copy(
                    current = matched,
                    currentQuality = info.quality,
                    resolvingId = null,
                    isPlaying = true,
                    positionMs = resumedPosition,
                    durationMs = if (c.duration > 0) c.duration else matched.durationMs,
                    notice = when {
                        // 直播只有一条流，没有「较高档」这回事，别拿音质降档的文案去糊它
                        song.extra.startsWith("live:") -> null
                        // 换源成功了顺手给个入口：点「去播放页」直接看封面/进度，
                        // 不用自己再找一次底部播放条（顶部悬浮提示 + 页面路由）
                        matched.sourceId != song.sourceId ->
                            Notice(
                                NoticeKind.Info,
                                "已切到${SourceRegistry.byId(matched.sourceId)?.displayName ?: matched.sourceId}播放",
                                route = com.yanchi.music.ui.NoticeRoute.Player,
                                routeLabel = "去播放页",
                            )
                        // 请求的档位拿不到时必须说话：否则用户点了「无损」、
                        // 界面还显示「标准」，看起来就是切换没反应
                        info.quality != read().quality ->
                            Notice(NoticeKind.Info, "《${song.title}》没有${read().quality.label}档，已用${info.quality.label}播放")
                        else -> null
                    },
                )
            }
            startTicker()
            loadLyrics(matched)
        }
    }

    // ==== 歌词 ====

    /**
     * 歌词只对当前曲目取，且跟随曲目切换重新拉。拿不到就留空，界面自动隐藏歌词入口。
     */
    private fun loadLyrics(song: Song) {
        lyricJob?.cancel()
        // 直播流没有歌词；以前还去找“跨源同款”，会把「广东交通之声 蜻蜓FM 直播」这种
        // 名字丢给二十个源搜一遍，日志里那串 0 条就是这么来的
        if (song.extra.startsWith("live:")) {
            write { it.copy(lyrics = emptyList(), lyricsLoading = false) }
            return
        }
        write { it.copy(lyrics = emptyList(), lyricsLoading = true) }
        lyricJob = scope.launch {
            val pair = fetchLyricWithFallback(song)
            val raw = pair?.first
            // 译文（网易云 tlyric / QQ 翻译 LRC）按时间戳并进同一行，界面画成原文下一行小字
            val lines = withContext(Dispatchers.Default) { LrcParser.parse(raw, pair?.second) }
            if (raw.isNullOrBlank()) {
                YLog.w("lyric", "${song.sourceId}/${song.id} 没有拿到歌词")
            } else if (lines.isEmpty()) {
                YLog.w("lyric", "${song.sourceId}/${song.id} 拿到 ${raw.length} 字符但解析不出时间戳")
            } else {
                val withTr = lines.count { !it.translation.isNullOrBlank() }
                YLog.i(
                    "lyric",
                    "${song.sourceId}/${song.id} -> ${raw.length} 字符, ${lines.size} 行" +
                        if (withTr > 0) "（其中 $withTr 行带译文）" else "",
                )
            }
            write { it.copy(lyrics = lines, lyricsLoading = false) }
        }
    }

    /**
     * 歌词：先问曲目自己的源；它没有（酷我、B站都不给）就拿「歌名 + 歌手」
     * 去别的源找同名曲借歌词——这才是「酷我播的歌也有歌词」的关键。
     */
    private suspend fun fetchLyricWithFallback(song: Song): Pair<String, String?>? {
        SourceRegistry.byId(song.sourceId)?.let { src ->
            val own = runCatching { src.lyricPair(song) }.getOrNull()
            if (!own?.first.isNullOrBlank() && own.first.contains("[0")) {
                YLog.i("lyric", "${src.id} 本源歌词命中: ${song.title}${if (!own.second.isNullOrBlank()) "（带译文）" else ""}")
                return own
            }
        }
        for (src in SourceRegistry.all().filter { it.id != song.sourceId }) {
            val candidates = runCatching {
                src.search("${song.title} ${song.artist}".trim(), size = 3)
            }.getOrDefault(emptyList())
            val match = candidates.firstOrNull {
                val t = it.title.trim()
                t == song.title.trim() || t.startsWith(song.title.trim())
            } ?: continue
            val pair = runCatching { src.lyricPair(match) }.getOrNull()
            if (!pair?.first.isNullOrBlank() && pair.first.contains("[0")) {
                YLog.i("lyric", "跨源借歌词 ${src.id}: ${match.title} / ${match.artist}")
                return pair
            }
        }
        return null
    }

    // ==== 失败提示 / 换源 ====

    /**
     * 「换个源」：挑一个本轮还没替用户试过的音频源，下一轮从它先搜同款。
     * 上限由 swapTried 兜着（每个源只试一次），不会出现两家源来回踢皮球。
     */
    private fun swapAndRetry() {
        val s = read()
        val song = s.current ?: s.queue.getOrNull(s.queueIndex) ?: return
        // 换源也按主力源优先：用户把这站设成音乐主力，出问题时先拿它试，而不是按注册顺序撞
        val next = SourceRegistry.primaryFirst(
            com.yanchi.music.core.source.SourceSlot.MUSIC,
            SourceRegistry.enabledMusicSites(),
        )
            .map { it.id }
            .firstOrNull { it != song.sourceId && it !in swapTried }
        if (next == null) {
            write {
                it.copy(notice = Notice(NoticeKind.Schema, "这首歌能试的源都试过了，暂时换个版本或稍后再来"))
            }
            return
        }
        swapTried += next
        forcedFirst = next
        YLog.i("stream", "用户点换源 -> " + next)
        load(read().queue, read().queueIndex)
    }

    /**
     * 解析失败时的提示：文案沿用 failureMessage，另外按失败原因给一个真正能点的动作。
     * 全是登录问题 → 「去内容源」；网络/超时 → 「重试」；纯会员 → 只提示不装按钮。
     */
    private fun failureNotice(song: Song, failures: List<ResolveFailure>): Notice {
        val text = failureMessage(song, failures)
        val reasons = failures.map { it.reason }
        return when {
            reasons.isNotEmpty() && reasons.all { it == ResolveFailReason.NEED_LOGIN } ->
                Notice(NoticeKind.Login, text, "去内容源")
            reasons.all { it == ResolveFailReason.TIMEOUT || it == ResolveFailReason.NETWORK } ->
                Notice(NoticeKind.Network, text, "换个源", onAction = { swapAndRetry() })
            reasons.isNotEmpty() && reasons.all { it == ResolveFailReason.NEED_VIP } ->
                Notice(NoticeKind.Paid, text)
            else -> Notice(NoticeKind.Schema, text, "换个源", onAction = { swapAndRetry() })
        }
    }

    private fun failureMessage(song: Song, failures: List<ResolveFailure>): String {
        if (failures.isEmpty()) return "《${song.title}》没有源能取到流"
        val login = failures.filter { it.reason == ResolveFailReason.NEED_LOGIN }
        val vip = failures.filter { it.reason == ResolveFailReason.NEED_VIP }
        val net = failures.filter { it.reason == ResolveFailReason.TIMEOUT || it.reason == ResolveFailReason.NETWORK }
        val names = { list: List<ResolveFailure> -> list.map { it.sourceName }.distinct().take(3).joinToString("、") }
        return when {
            login.size == failures.size ->
                "《${song.title}》需要登录：${names(login)}。去内容源登录后可解锁"
            net.size == failures.size ->
                "《${song.title}》没取到流：${names(net)} 超时或网络不通"
            vip.isNotEmpty() && (login.isEmpty() && net.isEmpty()) ->
                "《${song.title}》需要会员：${names(vip)} 已登录但没有该曲授权"
            else -> "《${song.title}》在所有源都不可用（" +
                failures.map { "${it.sourceName}:${it.reason.label}" }.distinct().take(4).joinToString("，") + "）"
        }
    }

    // ==== ticker ====

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                val c = controller ?: break
                // 每首歌都是独立的 MediaItem，播放器自己不会跨曲目走，播完必须由这里推进队列
                if (c.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    val s = read()
                    // 刚拖过进度条时不要立刻当成「播完」：拖到尾部会瞬间 ENDED,
                    // 以前这里每 500ms 触发一次 next()，于是拖一下能连跳好几首
                    if (System.currentTimeMillis() < seekGraceUntil) {
                        delay(500)
                        continue
                    }
                    when (s.repeatMode) {
                        1 -> { // 单曲循环：回到开头原地重播
                            c.seekTo(0)
                            c.play()
                            write { it.copy(positionMs = 0L) }
                            delay(200)
                            continue
                        }
                        // 顺序/随机都交给 next()，然后退出本循环：
                        // 新曲的 load() 会重建 ticker，不会在旧曲的 ENDED 上重复推进
                        else -> if (s.repeatMode == 2 || s.queueIndex + 1 < s.queue.size) {
                            scope.launch { next() }
                            break
                        } else {
                            write { it.copy(isPlaying = false, positionMs = it.durationMs) }
                            break
                        }
                    }
                }
                val dur = c.duration
                write {
                    val cur = it.current
                    val needPatch = dur > 0 && cur != null && cur.durationMs <= 0
                    val patched = if (needPatch) cur!!.copy(durationMs = dur) else cur
                    val real = c.currentPosition.coerceAtLeast(0)
                    val seekPending = pendingSeek >= 0 &&
                        System.currentTimeMillis() - pendingSeekAt < 3000 &&
                        kotlin.math.abs(real - pendingSeek) > 1500
                    // 位置必须夹在时长内：seek 目标跨曲残留、流时长变化都会让界面显示越界时间
                    val durForClamp = if (dur > 0) dur else it.durationMs
                    val pos = (if (seekPending) pendingSeek else real)
                        .coerceAtLeast(0L)
                        .let { p -> if (durForClamp > 0) p.coerceAtMost(durForClamp) else p }
                    it.copy(
                        isPlaying = c.isPlaying,
                        // seek 还没落地（缓冲中）时先按住目标位置，否则进度条会弹回旧点再跳过去
                        positionMs = pos,
                        // 时长未知时保留曲目元数据里的时长，避免进度条与时间跳成 0:00
                        durationMs = if (dur > 0) dur else it.durationMs,
                        current = patched,
                        // 播放器一拿到真实时长就回写到列表/队列，列表里的 --:-- 跟着消失
                        results = if (needPatch) it.results.map { s ->
                            if (s.sourceId == cur!!.sourceId && s.id == cur.id) s.copy(durationMs = dur) else s
                        } else it.results,
                        queue = if (needPatch) it.queue.map { s ->
                            if (s.sourceId == cur!!.sourceId && s.id == cur.id) s.copy(durationMs = dur) else s
                        } else it.queue,
                    )
                }
                if (pendingSeek >= 0 && System.currentTimeMillis() - pendingSeekAt >= 3000) pendingSeek = -1L
                delay(500)
            }
        }
    }

    fun clear() {
        ticker?.cancel()
        lyricJob?.cancel()
        controller = null
    }
}
