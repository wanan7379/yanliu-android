package com.yanchi.music.data.discover

import com.yanchi.music.core.source.FailKind
import com.yanchi.music.core.source.SourceFail
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 中间层的四条承诺，逐条用假源钉住（不联网、不算「mock 真实接口」——
 * 这里测的本来就是「合并/分页/补量/失败收敛」这套调度，跟站点无关）。
 *
 * 真实站点那边由 `DeclarativeSourceTest` 负责，两边分工不重叠。
 */
class ContentHubTest {

    /** 一个只会按剧本返回的假源：给了几页数据、第几页开始空、要不要抛错 */
    private class Fake(
        override val id: String,
        private val pages: List<List<String>>,
        private val fail: SourceFail? = null,
        private val alwaysFull: Boolean = false,
    ) : MusicSource {
        override val displayName get() = "假源$id"
        var calls = 0
            private set
        val askedPages = mutableListOf<Int>()

        override fun supportedQualities(): List<Quality> = Quality.fallbackChain

        override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = null
        override suspend fun lyric(song: Song): String? = null

        override suspend fun search(keyword: String, page: Int, size: Int): List<Song> {
            calls++
            askedPages += page
            fail?.let { throw it }
            if (alwaysFull) {
                // 无限供给：内容随页码变，用来测「翻页不会重复」
                return (0 until size).map { i ->
                    Song(
                        id = "$id:${page * size + i}", sourceId = id,
                        title = "歌${page * size + i}", artist = "人$id",
                        album = "", coverUrl = null, durationMs = 0L,
                    )
                }
            }
            val rows = pages.getOrNull(page).orEmpty()
            return rows.map {
                Song(id = "$id:$it", sourceId = id, title = it, artist = "人$id", album = "", coverUrl = null, durationMs = 0L)
            }
        }
    }

    @Before
    fun clear() {
        ContentHub.reset()
    }

    @Test
    fun 主力源够数就不去问备用源() {
        val a = Fake("a", listOf((1..20).map { "A$it" }))
        val b = Fake("b", listOf((1..20).map { "B$it" }))
        val page = runBlocking { ContentHub.songs(SourceSlot.MUSIC, "晴天", 0, 10, listOf(a, b)) }
        println("answered=${page.answered} a.calls=${a.calls} b.calls=${b.calls} hasMore=${page.hasMore}")
        assertEquals(10, page.items.size)
        assertEquals(listOf("a"), page.answered)
        assertEquals("备用源不该被打", 0, b.calls)
        assertTrue(page.hasMore)
    }

    @Test
    fun 主力源不够由备用源补到满页() {
        val a = Fake("a", listOf(listOf("A1", "A2")))
        val b = Fake("b", listOf((1..10).map { "B$it" }))
        val page = runBlocking { ContentHub.songs(SourceSlot.MUSIC, "晴天", 0, 10, listOf(a, b)) }
        println("answered=${page.answered} ids=${page.items.map { it.id }}")
        assertEquals(10, page.items.size)
        assertEquals(listOf("a", "b"), page.answered)
        assertTrue("补出来的应是 B 的歌", page.items.any { it.id.startsWith("b:") })
    }

    @Test
    fun 翻页各源游标前进且不重复() {
        val a = Fake("a", emptyList(), alwaysFull = true)
        val p0 = runBlocking { ContentHub.songs(SourceSlot.MUSIC, "接力", 0, 5, listOf(a)) }
        val p1 = runBlocking { ContentHub.songs(SourceSlot.MUSIC, "接力", 1, 5, listOf(a)) }
        println("p0=${p0.items.map { it.id }} p1=${p1.items.map { it.id }} 问过的页=${a.askedPages}")
        assertEquals(5, p0.items.size)
        assertEquals(5, p1.items.size)
        assertEquals("两页不能有交集", 0, p0.items.map { it.id }.intersect(p1.items.map { it.id }.toSet()).size)
        assertEquals("第二页应问源的第 1 页", listOf(0, 1), a.askedPages)
    }

    @Test
    fun 源抛错收敛成issue_而不是整页失败() {
        val bad = Fake("bad", emptyList(), fail = SourceFail(FailKind.Network, "403 风控"))
        val good = Fake("good", listOf((1..5).map { "G$it" }))
        val page = runBlocking { ContentHub.songs(SourceSlot.MUSIC, "花海", 0, 5, listOf(bad, good)) }
        println("answered=${page.answered} issues=${page.issues}")
        assertEquals(5, page.items.size)
        assertEquals(listOf("good"), page.answered)
        assertEquals(1, page.issues.size)
        assertEquals(FailKind.Network.label, page.issues.first().label)
        assertEquals("403 风控", page.issues.first().detail)
    }

    @Test
    fun 卡片分页也按同一套补量走() {
        val a = object : MusicSource {
            override val id = "ca"
            override val displayName = "卡A"
            override fun supportedQualities(): List<Quality> = Quality.fallbackChain
            override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = null
            override suspend fun lyric(song: Song): String? = null
            override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = emptyList()
            override suspend fun artistCards(keyword: String, size: Int, page: Int): List<com.yanchi.music.data.model.ArtistHit> =
                if (page == 0) listOf(
                    com.yanchi.music.data.model.ArtistHit(id = "1", name = "甲", sourceId = id),
                ) else emptyList()
        }
        val b = object : MusicSource {
            override val id = "cb"
            override val displayName = "卡B"
            override fun supportedQualities(): List<Quality> = Quality.fallbackChain
            override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = null
            override suspend fun lyric(song: Song): String? = null
            override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = emptyList()
            override suspend fun artistCards(keyword: String, size: Int, page: Int): List<com.yanchi.music.data.model.ArtistHit> =
                if (page == 0) listOf(
                    com.yanchi.music.data.model.ArtistHit(id = "1", name = "乙", sourceId = id),
                    com.yanchi.music.data.model.ArtistHit(id = "2", name = "丙", sourceId = id),
                ) else emptyList()
        }
        val page = runBlocking { ContentHub.artists("周", 0, 3, listOf(a, b)) }
        println("answered=${page.answered} artists=${page.items.map { "${it.sourceId}:${it.name}" }}")
        assertEquals(3, page.items.size)
        assertEquals("同 id 不同源都算不同条目", 3, page.items.map { "${it.sourceId}:${it.id}" }.distinct().size)
        assertEquals(listOf("ca", "cb"), page.answered)
    }

    // ---------------- 非音乐分类：视频 / MV / 发现页流 ----------------

    /** 视频源：第几页给几支、要不要只给一页、要不要抛错 */
    private class VideoFake(
        override val id: String,
        private val perPage: Int,
        private val pages: Int = 3,
        private val fail: SourceFail? = null,
    ) : MusicSource {
        override val displayName get() = "视频$id"
        val asked = mutableListOf<Int>()

        override fun supportedQualities(): List<Quality> = Quality.fallbackChain
        override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = null
        override suspend fun lyric(song: Song): String? = null
        override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = emptyList()

        /** 记下每次问的是不是「只要 MV」，用来验槽位语义 */
        val mvOnlyAsked = mutableListOf<Boolean>()

        override suspend fun videoSearch(
            keyword: String,
            page: Int,
            size: Int,
            mvOnly: Boolean,
        ): List<com.yanchi.music.data.model.MvItem> {
            asked += page
            mvOnlyAsked += mvOnly
            fail?.let { throw it }
            if (page >= pages) return emptyList()
            return (0 until perPage).map { i ->
                com.yanchi.music.data.model.MvItem(
                    id = "$id-p$page-$i",
                    title = "$id 第$page 页第$i 支",
                    author = "UP$id",
                    coverUrl = null,
                    durationMs = 0L,
                    sourceId = id,
                )
            }
        }
    }

    @Test
    fun 视频列表走同一套主力优先与补量() {
        // 主力只给 2 支（且它声明只有一页），备用源要把它补满一屏
        val main = VideoFake("vt", perPage = 2, pages = 1)
        val backup = VideoFake("vb", perPage = 6, pages = 3)
        val page = runBlocking { ContentHub.videos(SourceSlot.VIDEO, "周杰伦", 0, 6, listOf(main, backup)) }
        println("answered=${page.answered} ids=${page.items.map { it.id }} hasMore=${page.hasMore}")
        assertEquals(6, page.items.size)
        assertEquals("主力先答、备用补量", listOf("vt", "vb"), page.answered)
        assertEquals("主力那两支要排在前面", listOf("vt", "vt"), page.items.take(2).map { it.sourceId })
        assertTrue("首页不该问主力的第 2 页", main.asked.none { it > 0 })
    }

    @Test
    fun 只给一页的视频源_翻页时不会被反复打() {
        // 抖音式：签名跟关键词绑死，只有第 0 页（每页给 3 支，比要的 4 支少 = 自己承认没下一页）
        val douyin = VideoFake("dy", perPage = 3, pages = 1)
        val bili = VideoFake("bl", perPage = 4, pages = 4)
        val p0 = runBlocking { ContentHub.videos(SourceSlot.MV, "翻唱", 0, 4, listOf(douyin, bili)) }
        val p1 = runBlocking { ContentHub.videos(SourceSlot.MV, "翻唱", 1, 4, listOf(douyin, bili)) }
        println("p0=${p0.items.map { it.id }} p1=${p1.items.map { it.id }} 抖音问过=${douyin.asked}")
        assertEquals(4, p0.items.size)
        assertTrue("第二页还要有东西", p1.items.isNotEmpty())
        assertEquals("两页不能有交集", 0, p0.items.map { it.id }.intersect(p1.items.map { it.id }.toSet()).size)
        assertEquals("只有一页的源被问过一次就到底", listOf(0), douyin.asked)
        assertTrue("能翻页的源要接着往下问", bili.asked.contains(1))
    }

    @Test
    fun 视频搜索失败收敛成issue_而不是整栏空白无解释() {
        val bad = VideoFake("vb", perPage = 0, fail = SourceFail(FailKind.Network, "412 风控"))
        val page = runBlocking { ContentHub.videos(SourceSlot.VIDEO, "测试", 0, 10, listOf(bad)) }
        println("items=${page.items.size} issues=${page.issues}")
        assertTrue(page.items.isEmpty())
        assertEquals(1, page.issues.size)
        assertEquals(VideoFake("vb", 0).displayName, page.issues.first().displayName)
        assertEquals("412 风控", page.issues.first().detail)
    }

    /** 发现页流源：每页给固定几张卡，用来测「轮转混合 + 跨页不重」 */
    private class FeedFake(override val id: String, private val perPage: Int) : MusicSource {
        override val displayName get() = "流$id"
        override val kinds: Set<MediaKind> = setOf(MediaKind.RADIO)
        override fun supportedQualities(): List<Quality> = Quality.fallbackChain
        override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = null
        override suspend fun lyric(song: Song): String? = null
        override suspend fun search(keyword: String, page: Int, size: Int): List<Song> = emptyList()

        override suspend fun albumFeed(kind: MediaKind, page: Int, size: Int): List<com.yanchi.music.data.model.AlbumHit> =
            (0 until perPage).map { i ->
                com.yanchi.music.data.model.AlbumHit(
                    id = "$id-$page-$i",
                    name = "$id p$page #$i",
                    artist = "主播$id",
                    coverUrl = null,
                    kind = "radio",
                    sourceId = id,
                )
            }
    }

    @Test
    fun 发现页流按源轮转混合_而不是一家占满() {
        val a = FeedFake("fa", perPage = 6)
        val b = FeedFake("fb", perPage = 6)
        val page = runBlocking { ContentHub.feed(MediaKind.RADIO, 0, 8, listOf(a, b), perSource = 6) }
        println("owners=${page.items.map { it.sourceId }} answered=${page.answered}")
        assertEquals(8, page.items.size)
        assertTrue("两家都该露脸", page.items.map { it.sourceId }.distinct().size == 2)
        assertEquals("第一张来自列表第一家", "fa", page.items.first().sourceId)
        assertEquals("第二张该换一家", "fb", page.items[1].sourceId)
        assertEquals(listOf("fa", "fb"), page.answered)
    }

    @Test
    fun 发现页流翻页不重复() {
        val a = FeedFake("fa", perPage = 6)
        val p0 = runBlocking { ContentHub.feed(MediaKind.RADIO, 0, 6, listOf(a), perSource = 6) }
        val p1 = runBlocking { ContentHub.feed(MediaKind.RADIO, 1, 6, listOf(a), perSource = 6) }
        println("p0=${p0.items.map { it.id }} p1=${p1.items.map { it.id }}")
        assertEquals(6, p0.items.size)
        assertEquals(6, p1.items.size)
        assertEquals("两页不能有交集", 0, p0.items.map { it.id }.intersect(p1.items.map { it.id }.toSet()).size)
        assertTrue("满页就该说还有", p0.hasMore)
    }

    @Test
    fun 发现页换一批_同一页再问一次不能被自己的去重清空() {
        // 「换一批」就是再问一次 page 0。去重必须是**页内**的：
        // 跨页记住会把这一整页当成「刚看过」而全部过掉，界面就变成空白。
        val a = FeedFake("fa", perPage = 6)
        val first = runBlocking { ContentHub.feed(MediaKind.RADIO, 0, 6, listOf(a), perSource = 6) }
        val again = runBlocking { ContentHub.feed(MediaKind.RADIO, 0, 6, listOf(a), perSource = 6) }
        println("first=${first.items.size} again=${again.items.size}")
        assertEquals(6, first.items.size)
        assertEquals("换一批不能空", 6, again.items.size)
    }

    @Test
    fun MV槽位把范围收成音乐视频_视频槽位不收() {
        // 搜索页「视频」和「MV」是两个 tab：同一个词，前者要普通视频，后者只要 MV。
        // 这件事以前由 SearchController 分别传 `appendMvSuffix` 给 B 站，现在由槽位决定。
        val src = VideoFake("vt", perPage = 2, pages = 2)
        runBlocking { ContentHub.videos(SourceSlot.VIDEO, "晴天", 0, 2, listOf(src)) }
        runBlocking { ContentHub.videos(SourceSlot.MV, "晴天", 0, 2, listOf(src)) }
        println("mvOnlyAsked=${src.mvOnlyAsked}")
        assertEquals(listOf(false, true), src.mvOnlyAsked)
    }
}
