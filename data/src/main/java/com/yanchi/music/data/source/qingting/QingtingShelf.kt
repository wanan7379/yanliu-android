package com.yanchi.music.data.source.qingting

import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Shelf
import com.yanchi.music.data.source.ShelfSource

/**
 * 蜻蜓FM 的发现页书架（`ShelfSource` 的蜻蜓实现）。
 *
 * 为什么单独拎出来：`QingtingDiscover` 里那套 `BOOK_CATS` / `categoryContent` / `radioRegions`
 * 一直被界面直接调（`MusicViewModel` 4 处、`AppScaffold` 1 处），
 * 等于「发现页的导航骨架」硬绑蜻蜓。这里只做转接，一行网络逻辑都不加：
 * 请求、签名、字段解析仍然在 [QingtingDiscover]。
 *
 * 电台语义（实测 2026-12-29 复核）：
 * - `/api/mobile/radiopage/list/hot` 回 `Not Found`，所以 `"hot"` / 空串统一落到
 *   接口给的第一个地区（`网络台` id=407），不再让界面点「热门」拿到空屏；
 * - 电台条目是**直播频率**（`kind="radio"`），点进去没有节目单，直接开播流。
 */
object QingtingShelf : ShelfSource {

    override val id: String = "qingting"

    override val shelfName: String = "蜻蜓"

    override val hasBooks: Boolean get() = true

    override val hasRadios: Boolean get() = true

    override val radioIsLive: Boolean get() = true

    override fun bookCategories(): List<Pair<String, String>> = QingtingDiscover.BOOK_CATS

    /** `"hot"` 是热销榜（界面 chip 自己拼的那个），其余是首页真实分类 id */
    override suspend fun bookShelf(catId: String): List<Shelf> =
        if (catId == HOT) {
            val items = QingtingDiscover.hotBooks()
            if (items.isEmpty()) emptyList() else listOf(Shelf("热销榜", items))
        } else {
            QingtingDiscover.categoryContent(catId).map { Shelf(it.first, it.second) }
        }

    override suspend fun radioRegions(): List<Pair<String, String>> = QingtingDiscover.radioRegions()

    override suspend fun radioShelf(regionId: String): List<AlbumHit> =
        QingtingDiscover.radioByRegion(resolveRegion(regionId))

    /** 空串/`"hot"` 不是真地区：换成接口给的第一个地区；一个地区都没拿到才原样去问 */
    private suspend fun resolveRegion(regionId: String): String {
        if (regionId.isNotBlank() && regionId != HOT) return regionId
        val first = QingtingDiscover.radioRegions().firstOrNull()?.second
        return first ?: regionId
    }

    private const val HOT = "hot"
}
