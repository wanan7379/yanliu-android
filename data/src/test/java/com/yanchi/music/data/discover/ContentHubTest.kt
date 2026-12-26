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
}
