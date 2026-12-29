package com.yanchi.music.ui.search

import com.yanchi.music.data.discover.ContentHub
import com.yanchi.music.data.local.PlaybackPrefs
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.model.Song
import com.yanchi.music.data.model.StreamInfo
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.ui.UiState
import com.yanchi.music.ui.testing.FakePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 搜索控制器在「假源」下的调度口径：一次搜索怎么写状态、翻页是追加还是覆盖、空词不打扰。
 *
 * 这些用例**不联网、不起设备**：源由参数直接给（[SearchController] 的 `sourcesFor`），
 * 搜索词记录也只是个 lambda。真实站点的字段断言在 `:data` 的 `DeclarativeSourceTest`，
 * 两边分工不重叠。
 */
class SearchControllerTest {

    /** 按页码给几页歌的假源，其余能力一律没有 */
    private class FakeSongSource(
        override val id: String,
        private val pages: List<List<Song>>,
    ) : MusicSource {
        override val displayName get() = "假源$id"

        override fun supportedQualities(): List<Quality> = Quality.fallbackChain
        override suspend fun resolveStream(song: Song, preferred: Quality): StreamInfo? = null
        override suspend fun lyric(song: Song): String? = null
        override suspend fun search(keyword: String, page: Int, size: Int): List<Song> =
            pages.getOrNull(page).orEmpty()
    }

    /** 一个可变的「ViewModel 状态」，controller 的 read/write 就落在这上面 */
    private class Holder(
        sources: List<MusicSource>,
        val searchedWords: MutableList<String> = mutableListOf(),
    ) {
        var state = UiState()
        val controller = SearchController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            read = { state },
            write = { transform -> state = transform(state) },
            sourcesFor = { sources },
            rememberSearch = { searchedWords += it },
        )
    }

    private fun songs(sourceId: String, count: Int, page: Int = 0): List<Song> = (1..count).map { i ->
        val n = page * 100 + i
        Song(
            id = "$sourceId:$n", sourceId = sourceId, title = "歌$n", artist = "人$sourceId",
            album = "", coverUrl = null, durationMs = 1_000L,
        )
    }

    @Before
    fun resetHub() {
        // UiState 的默认音质来自 PlaybackPrefs（内部是一个 lateinit 的 SharedPreferences）。
        // 纯 JVM 用例没有 Context 可 init，直接把假 prefs 塞进那个字段——
        // 比给生产代码开一个「测试专用 init」的口子更干净。
        PlaybackPrefs::class.java.getDeclaredField("prefs").apply {
            isAccessible = true
            set(PlaybackPrefs, FakePrefs())
        }
        // ContentHub 记着每个查询翻到第几页，用例之间要清掉，否则第二例会以为已经拿过第 0 页
        ContentHub.reset()
    }

    @Test
    fun `一次搜索把假源的结果写进状态，并记下搜索词`() {
        val holder = Holder(listOf(FakeSongSource("a", listOf(songs("a", 2)))))
        holder.state = holder.state.copy(query = "周杰伦")

        holder.controller.search()
        awaitUntil("搜索没有落地") { holder.state.results.size == 2 }

        assertEquals(listOf("周杰伦"), holder.searchedWords)
        assertEquals(listOf("a:1", "a:2"), holder.state.results.map { it.id })
        assertFalse(holder.state.loading)
    }

    @Test
    fun `翻页是追加而不是覆盖，页码跟着走`() {
        val holder = Holder(listOf(FakeSongSource("a", listOf(songs("a", 20), songs("a", 2, page = 1)))))
        holder.state = holder.state.copy(query = "稻香")

        holder.controller.search()
        awaitUntil("第一页没有落地") { holder.state.results.size == 20 }

        holder.controller.loadMore()
        awaitUntil("翻页没有落地") { holder.state.page == 1 }

        // 第一页的 20 条还在，后面接上第 1 页的 2 条；这个源已经交空，hasMore 归 false
        assertEquals(22, holder.state.results.size)
        assertEquals(listOf("a:101", "a:102"), holder.state.results.takeLast(2).map { it.id })
        assertFalse(holder.state.hasMore)
        assertFalse(holder.state.loadingMore)
    }

    @Test
    fun `空搜索词不触发搜索，也不写历史`() {
        val holder = Holder(listOf(FakeSongSource("a", listOf(songs("a", 2)))))
        holder.state = holder.state.copy(query = "   ")

        holder.controller.search()

        assertTrue(holder.searchedWords.isEmpty())
        assertTrue(holder.state.results.isEmpty())
        assertFalse(holder.state.loading)
    }

    /** 等后台的 launch 落地：控制器把活丢进 scope，用例只能看状态什么时候写完 */
    private fun awaitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10L)
        }
        throw AssertionError(what)
    }
}
