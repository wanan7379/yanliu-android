package com.yanchi.music.data.source.decl

import com.yanchi.music.core.json.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 直播源的**声明式**描述：一段请求 + 一份字段映射，产出 `LiveRoom` / `LiveArea`。
 *
 * 和音乐源（[SourceConfig]）分开是有原因的：直播没有「一首歌 → 一条直链」那套，
 * 而音乐配置里也放不下分区树。两边**共用**的是取数管道——[SearchConfig] 的
 * `url/params/headers/listPath/listPaths/regex/dom/fields/filter/limit` 一字不改地复用，
 * 所以「一条响应 → 一堆行 → 按路径取字段」这套只在 `DeclText` 里写一次。
 *
 * 边界（故意的）：只覆盖「列表」这类能力——推荐流、搜索、分区树、分区房间。
 * 取流（m3u8 要按线路逐条探）、弹幕（长连接 + 二进制协议）、关注（要登录态与站点专属
 * 签名）仍然留在 Kotlin 里：那些不是「换一串参数」能表达的，塞进配置会长成一门脚本语言。
 */
data class LiveConfig(
    val schema: Int,
    val id: String,
    val liveName: String,
    val note: String,
    val searchable: Boolean,
    val hasAreas: Boolean,
    /** 能不能给原生播放地址。只影响界面文案，播不播得动仍以 `play()` 的结果为准 */
    val nativePlay: Boolean,
    /** 分区房间支持哪些排序键（`LiveSort` 的键）。空 = 只有站点默认顺序 */
    val areaSorts: List<String>,
    /** 卡片第二个数字的口径（`LiveSecond` 名）：`NONE` / `WATCHED` / `ACTIVITY` / `LIKE` */
    val secondKind: String,
    /** 站方网页地址模板，`${roomId}` 换成房间号。空 = 这个源没有可回落的网页 */
    val webUrl: String,
    val recommend: LiveQuery?,
    val search: LiveQuery?,
    /** 分区树：一页一个请求，每页挂在一个一级分区下 */
    val areas: List<LiveAreaPage>,
    val areaRooms: LiveQuery?,
)

/** 一段取数：请求描述 + 参数前置条件。 */
data class LiveQuery(
    val query: SearchConfig,
    /**
     * 这些参数展开后必须非空，否则这次请求根本不发。
     *
     * 虎牙的分区只认 `gameId`：一级分区下选「全部」时没有对应接口，
     * 打过去 `gameId=` 会回一份**混排**列表，被界面当成「这个分类的房间」——比空更糟。
     */
    val requireParams: List<String> = emptyList(),
)

/**
 * 分区树的一页。`id`/`name`/`group` 是这个一级分区自己的三个值：
 * 一级名字在页面上经常拿不到（虎牙四个页的 `<title>` 全一样），只能由配置写上。
 */
data class LiveAreaPage(
    val id: String,
    val name: String,
    val group: String,
    val query: SearchConfig,
)

/**
 * 直播配置的解析。字段规则、路径、正则、dom 全都复用 [SourceConfigParser] 的那一套，
 * 这里只负责「把几段取数按直播的语义装起来」。
 */
object LiveConfigParser {

    const val SCHEMA = 1

    fun parse(text: String): LiveConfig {
        val o = AppJson.parseToJsonElement(text).jsonObject
        val schema = o.s("schema")?.toIntOrNull() ?: SCHEMA
        require(schema == SCHEMA) { "schema=$schema 不认识，当前只认 $SCHEMA" }

        val id = o.s("id")?.trim().orEmpty()
        require(id.isNotEmpty()) { "缺 id" }
        require(id.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "id 只允许字母数字下划线：$id" }

        val pages = (o["areas"] as? JsonArray).orEmpty().mapNotNull { el ->
            val p = el as? JsonObject ?: return@mapNotNull null
            val pid = p.s("id")?.trim().orEmpty()
            val name = p.s("name")?.trim().orEmpty()
            if (pid.isBlank() || name.isBlank()) return@mapNotNull null
            LiveAreaPage(
                id = pid,
                name = name,
                group = p.s("group")?.trim().orEmpty(),
                query = SourceConfigParser.queryOf(p),
            )
        }

        return LiveConfig(
            schema = schema,
            id = id,
            liveName = o.s("liveName")?.trim().takeUnless { it.isNullOrEmpty() } ?: id,
            note = o.s("note").orEmpty(),
            searchable = o.s("searchable")?.toBooleanStrictOrNull() ?: (o.o("search") != null),
            hasAreas = o.s("hasAreas")?.toBooleanStrictOrNull() ?: pages.isNotEmpty(),
            nativePlay = o.s("nativePlay")?.toBooleanStrictOrNull() ?: false,
            areaSorts = (o["areaSorts"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                .filter { it.isNotEmpty() },
            secondKind = o.s("secondKind")?.uppercase() ?: "NONE",
            webUrl = o.s("webUrl").orEmpty(),
            recommend = o.o("recommend")?.let(::queryOf),
            search = o.o("search")?.let(::queryOf),
            areas = pages,
            areaRooms = o.o("areaRooms")?.let(::queryOf),
        )
    }

    private fun queryOf(o: JsonObject): LiveQuery = LiveQuery(
        query = SourceConfigParser.queryOf(o),
        requireParams = (o["requireParams"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            .filter { it.isNotEmpty() },
    )

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.o(k: String): JsonObject? = this[k] as? JsonObject
}
