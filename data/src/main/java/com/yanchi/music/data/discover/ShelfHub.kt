package com.yanchi.music.data.discover

import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.AlbumHit
import com.yanchi.music.data.model.Shelf
import com.yanchi.music.data.source.ShelfSource

/**
 * 发现页书架的中间层。界面（`MusicViewModel` / `AppScaffold` / `PlaybackController`）
 * 只跟它说话，不认蜻蜓这个具体实现（念澄 2026-12-29：UI 不许指定源）。
 *
 * 形状比 [com.yanchi.music.data.live.LiveHub] 更薄：书架是「导航入口」，不做多源混排，
 * 一类书架**当前只由一家给**（听书＝[books]、电台＝[radios]）。以后要换站或加一家，
 * 只是 `register(...)` 多一行，界面那几处 `<被剪掉>` 一行都不用改。
 *
 * 谁算「当前这家」：注册顺序里第一个声明了该能力的源。
 * 注册顺序在 `SourceList.registerAll` 里，和主力源槽是两回事 —— 书架跟着能力走，
 * 用户把某个主力源换掉，不会让发现页的听书入口凭空消失。
 */
object ShelfHub {

    private val sources = LinkedHashMap<String, ShelfSource>()

    fun register(s: ShelfSource) {
        sources[s.id] = s
        YLog.i(
            "shelf",
            "书架源注册 ${s.id}（${s.shelfName}）：听书=${if (s.hasBooks) "有" else "无"} " +
                "电台=${if (s.hasRadios) "有" else "无"}${if (s.radioIsLive) "（直播频率）" else ""}",
        )
    }

    fun all(): List<ShelfSource> = sources.values.toList()

    fun source(id: String): ShelfSource? = sources[id]

    /** 给听书架的这一家；没人能听书就是 null，界面据此退回「卡片流」 */
    fun books(): ShelfSource? = sources.values.firstOrNull { it.hasBooks }

    /** 给电台架的这家；没有就 null */
    fun radios(): ShelfSource? = sources.values.firstOrNull { it.hasRadios }

    /** 听书子分类（分类名 to id）；没源就空表，界面自己会不画那排 chip */
    fun bookCategories(): List<Pair<String, String>> = books()?.bookCategories().orEmpty()

    /** 电台地区（地区名 to id） */
    suspend fun radioRegions(): List<Pair<String, String>> = radios()?.radioRegions().orEmpty()

    suspend fun bookShelf(catId: String): List<Shelf> = books()?.bookShelf(catId).orEmpty()

    suspend fun radioShelf(regionId: String): List<AlbumHit> = radios()?.radioShelf(regionId).orEmpty()

    /**
     * 这条电台卡片点了该直接开播，还是该进专辑详情。
     *
     * 判据是「产出它的那家源说自己的电台是直播频率」，不是拿源 id 比字符串 ——
     * 以前 `if (hit.kind == "radio" && hit.sourceId == "qingting")` 写死在界面里，
     * 换个站就是 404。
     */
    fun isLiveRadio(hit: AlbumHit): Boolean =
        hit.kind == "radio" && sources[hit.sourceId]?.radioIsLive == true

    /** 播放器署名用：「蜻蜓 直播」；源没注册过就退回源 id */
    fun stationLabel(sourceId: String): String =
        (sources[sourceId]?.shelfName ?: sourceId) + " 直播"

    /**
     * 只给单测：清空注册表。
     * `ShelfHub` 是全局单例，用例之间会互相看到对方注册的假源，`books()` 取到谁全看跑的顺序。
     */
    internal fun clearForTest() {
        sources.clear()
    }

    /** 只给日志/自检用，界面不读 */
    fun summary(): String =
        if (sources.isEmpty()) "无" else sources.values.joinToString(",") { it.id }
}
