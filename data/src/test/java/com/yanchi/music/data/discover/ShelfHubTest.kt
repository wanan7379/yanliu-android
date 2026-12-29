package com.yanchi.music.data.discover

import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Shelf
import com.yanchi.music.data.source.ShelfSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B15：书架中间层。验三件事——
 * 1. 「谁能给书架」按能力挑，界面不用再比 `sourceId == "qingting"`；
 * 2. `isLiveRadio` 判的是「产出它的源怎么说」，不是卡片的字面来源；
 * 3. 没源时不炸、返回空表。
 */
class ShelfHubTest {

    private class FakeShelf(
        override val id: String,
        override val hasBooks: Boolean = false,
        override val hasRadios: Boolean = false,
        override val radioIsLive: Boolean = false,
    ) : ShelfSource {
        override val shelfName: String = "假站$id"
        var lastBookCat: String? = null
        var lastRegion: String? = null

        override fun bookCategories(): List<Pair<String, String>> =
            if (hasBooks) listOf("小说" to "521", "评书" to "3496") else emptyList()

        override suspend fun bookShelf(catId: String): List<Shelf> {
            lastBookCat = catId
            return if (hasBooks) listOf(Shelf("今日必听", listOf(hit("book-$catId", "album")))) else emptyList()
        }

        override suspend fun radioRegions(): List<Pair<String, String>> =
            if (hasRadios) listOf("网络台" to "407", "北京" to "3") else emptyList()

        override suspend fun radioShelf(regionId: String): List<AlbumHit> {
            lastRegion = regionId
            return if (hasRadios) listOf(hit("radio-$regionId", "radio")) else emptyList()
        }

        private fun hit(id: String, kind: String) = AlbumHit(id = id, name = id, sourceId = this.id, kind = kind)
    }

    @Before
    fun setUp() = ShelfHub.clearForTest()

    @After
    fun tearDown() = ShelfHub.clearForTest()

    @Test
    fun 按能力挑而不是按源_id_比字符串() {
        // 一个只有电台的源先注册，它不该被当成听书架的提供者
        ShelfHub.register(FakeShelf("radioOnly", hasRadios = true))
        ShelfHub.register(FakeShelf("booksOnly", hasBooks = true))

        assertEquals("booksOnly", ShelfHub.books()?.id)
        assertEquals("radioOnly", ShelfHub.radios()?.id)
        assertEquals(listOf("小说" to "521", "评书" to "3496"), ShelfHub.bookCategories())
    }

    @Test
    fun 一个源都没有时全是空表不抛() {
        assertNull(ShelfHub.books())
        assertNull(ShelfHub.radios())
        assertTrue(ShelfHub.bookCategories().isEmpty())
        assertTrue(runBlocking { ShelfHub.bookShelf("521") }.isEmpty())
        assertTrue(runBlocking { ShelfHub.radioShelf("407") }.isEmpty())
        assertEquals("无", ShelfHub.summary())
    }

    @Test
    fun 书架请求原样转给该源并带上分类_id() {
        val s = FakeShelf("q", hasBooks = true, hasRadios = true)
        ShelfHub.register(s)

        val shelves = runBlocking { ShelfHub.bookShelf("3496") }
        assertEquals("3496", s.lastBookCat)
        assertEquals(1, shelves.size)
        assertEquals("今日必听", shelves[0].title)

        runBlocking { ShelfHub.radioShelf("3") }
        assertEquals("3", s.lastRegion)
    }

    @Test
    fun 直播频率由源申报而不是写死来源() {
        ShelfHub.register(FakeShelf("live", hasRadios = true, radioIsLive = true))
        ShelfHub.register(FakeShelf("podcast", hasRadios = true))

        assertTrue(ShelfHub.isLiveRadio(AlbumHit(id = "1", name = "台", sourceId = "live", kind = "radio")))
        // 同一个源，但卡片不是电台：不能当直播频率
        assertFalse(ShelfHub.isLiveRadio(AlbumHit(id = "1", name = "专辑", sourceId = "live", kind = "album")))
        // 电台卡片，但源没申报（那是真专辑，进详情）
        assertFalse(ShelfHub.isLiveRadio(AlbumHit(id = "1", name = "节目", sourceId = "podcast", kind = "radio")))
        // 没注册过的源：一律当专辑，宁可进详情也别瞎开流
        assertFalse(ShelfHub.isLiveRadio(AlbumHit(id = "1", name = "x", sourceId = "ghost", kind = "radio")))
    }

    @Test
    fun 播放器署名取源自己的名字_未注册退回源_id() {
        ShelfHub.register(FakeShelf("live", hasRadios = true, radioIsLive = true))
        assertEquals("假站live 直播", ShelfHub.stationLabel("live"))
        assertEquals("ghost 直播", ShelfHub.stationLabel("ghost"))
    }
}
