package com.yanchi.music.ui.screens.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanchi.music.core.auth.AuthProbe
import com.yanchi.music.core.auth.LoginSpecs
import com.yanchi.music.core.coroutines.io
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.MediaKind
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.data.source.SourceRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 内容源页的「已接入源」列表 + 「只有直播能力」的那一小块。
 *
 * 第三刀（2026-12-29）：`SourcesScreen` 700 行里这一半是**列表**，和页面骨架没关系 ——
 * 筛选 chip、搜源框、只看已开启、逐行开关、逐行「试一下」，状态全在这块自己身上
 * （`srcFilter` / `onlyEnabled` / `srcQuery` / `probing` / `probeResult`），
 * 页面根本不用知道。搬出来只做一件事：父级不再替它持有这五份状态。
 * 父级只留 `srcTick`（注册表变没变）和 `toggles` / `authStates`（页面别处也在读）。
 */

/**
 * 「测一下」的默认预算。慢源（现签、探多节点）在 `spec.probeBudgetMs` 里自己加宽。
 */
private const val PROBE_BUDGET_MS = 9_000L

/**
 * 没在 `spec.probeKeyword` 里写词的源，按类别给默认：听书/电台拿书名试，音源拿歌名试。
 *
 * 判断依据是 `kinds`，不是源 id —— 以前这里是 `when (id) { "lrts","ximalaya",... }`，
 * 界面因此知道了一串源 id，加一个听书站还得回来添一行。
 */
private fun defaultProbeKeyword(src: com.yanchi.music.data.source.MusicSource): String {
    val k = src.kinds
    val bookLike = com.yanchi.music.data.source.MediaKind.AUDIO !in k &&
        (com.yanchi.music.data.source.MediaKind.AUDIOBOOK in k ||
            com.yanchi.music.data.source.MediaKind.RADIO in k)
    return if (bookLike) "鬼吹灯" else "周杰伦 晴天"
}

/** 在手机本机对单个源真搜一次，返回给人看的结论 */
private suspend fun probeSource(src: com.yanchi.music.data.source.MusicSource): String {
    // 预算与关键词都问源自己；以前是两个 `when (id)` 写在界面里
    val budget = src.spec.probeBudgetMs.takeIf { it > 0L } ?: PROBE_BUDGET_MS
    // 有自定义试法的源先让它自己来（抖音：没有关键词搜索，只能让页面现签看条目数）
    src.selfProbe(budget)?.let { return it }
    // 视频站不能拿搜歌去探：拿「周杰伦 晴天」去问永远是空，
    // 界面上就写成「✓ 通但 0 条」——等于把「不支持」说成「没数据」。
    val videoOnly = com.yanchi.music.data.source.MediaKind.AUDIO !in src.kinds &&
        com.yanchi.music.data.source.MediaKind.VIDEO in src.kinds
    val keyword = src.spec.probeKeyword.ifEmpty { defaultProbeKeyword(src) }
    val probeWord = if (videoOnly) "周杰伦" else keyword
    val t0 = System.currentTimeMillis()
    // 9 秒对要现签、要探多节点的源不够：实测咪咕第一遍超时、第二遍 6.4 秒才回来。
    // 所以预算由源声明（见 `SourceSpec.probeBudgetMs`），饿死式超时只在真的连不上时才出现。
    return try {
        val first = kotlinx.coroutines.withTimeoutOrNull(budget) {
            if (videoOnly) src.videoSearch(probeWord, 0, 10) else src.search(probeWord, 0, 10)
        }
        // 超时再给一次机会：一次抖动不该在清单里留个「✗ 超时」的假结论
        val list = first ?: kotlinx.coroutines.withTimeoutOrNull(budget) {
            if (videoOnly) src.videoSearch(probeWord, 0, 10) else src.search(probeWord, 0, 10)
        } ?: return "✗ 超时（${budget / 1000}s × 2）"
        val ms = System.currentTimeMillis() - t0
        if (list.isEmpty()) {
            // 懒人听书未登录时 body 里就是 485，search 按契约返回空；
            // 这时候写「✓ 通但 0 条」等于骗人，直接说清要登录
            val spec = com.yanchi.music.core.auth.LoginSpecs.every.firstOrNull { it.sourceId == src.id }
            if (spec != null && !loggedIn(spec)) "△ 需登录（未登录回 485） · ${ms}ms"
            else "✓ 通但 0 条 · ${ms}ms"
        } else "✓ ${list.size} ${if (videoOnly) "支" else "条"} · ${ms}ms"
    } catch (e: Throwable) {
        // 试一下的结果要说清是哪一类失败，别只把异常文案截 40 字贴上来
        val fail = com.yanchi.music.core.source.Fails.of(e)
        "✗ ${fail.kind.label} · " + fail.detail.take(40)
    }
}


/** 听书/电台源按书名探，音源按歌名探：只影响这一屏的「试一下」，和真搜索无关 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceListSection(
    tick: Int,
    toggles: MutableMap<String, Boolean>,
    authStates: Map<String, AuthProbe.Result>,
) {
    val scope = rememberCoroutineScope()
    var probing by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("已接入 · ${SourceRegistry.online().size} 个", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            Text(
                if (probing) "正在本机实测…" else "在本机实测一遍",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !probing) {
                        probing = true
                        probeResult = emptyMap()
                        scope.launch {
                            // 谁先测完谁先上屏：同时最多 4 个在跑，每出一条就刷一条，
                            // 不让用户盯着「正在实测」等全部跑完
                            coroutineScope {
                                val gate = Semaphore(4)
                                // 有的源光测一次就要起 WebView 现签十几秒，混进来会把整轮拖死，
                                // 它自己去说「这次批量里不参加」（`MusicSource.probeInBatch`）
                                SourceRegistry.online().filter { it.probeInBatch }.forEach { src ->
                                    launch(Dispatchers.IO) {
                                        gate.withPermit {
                                            val res = probeSource(src)
                                            withContext(Dispatchers.Main) {
                                                probeResult = probeResult + (src.id to res)
                                            }
                                        }
                                    }
                                }
                            }
                            probing = false
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        // 筛选：20+ 行平铺时最常问的就是「哪些还要登录」和「哪些能放视频」
        var srcFilter by remember { mutableStateOf("全部") }
        // 「直播」是一类独立能力（LiveSource，不是 MusicSource），以前只在「分类主力源」里露过一行，
        // 筛选 chip 和源列表里根本没有它 —— 用户想「只看能直播的源」无从下手。
        val filters = listOf("全部", "仅未登录", "音频", "视频", "有声书", "电台", "直播")
        // 31 个源平铺下来要滚好几屏，而日常真正会动的只有开着的那十来个。
        // 默认「只看已开启」，关掉的源折叠在「全部」里，需要时再切过去。
        var onlyEnabled by remember { mutableStateOf(true) }
        var srcQuery by remember { mutableStateOf("") }
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            filters.forEach { f ->
                val on = srcFilter == f
                Text(
                    text = f,
                    fontSize = 12.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (on) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .clickable { srcFilter = f }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = srcQuery,
                onValueChange = { srcQuery = it },
                placeholder = { Text("搜源名", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
            )
            val on = onlyEnabled
            Text(
                if (on) "只看已开启" else "全部 ${SourceRegistry.all().size} 个",
                fontSize = 12.sp,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onlyEnabled = !onlyEnabled }
                    .padding(horizontal = 11.dp, vertical = 7.dp),
            )
        }
        Spacer(Modifier.height(10.dp))

        // 需要登录但还没登的源：只有它才吃「仅未登录」这个筛子
        // 「仅未登录」这个筛子：没凭据的、以及**凭据已被服务端作废**的都算——这两种用户都得去登一次。
        // UNKNOWN 不算：有凭据、只是没验过，把它塞进来会让人以为登录没了。
        val needsLoginUnlogged = { id: String ->
            val spec = LoginSpecs.every.firstOrNull { it.sourceId == id }
            if (spec == null) false else when (authStateOf(spec, authStates)) {
                com.yanchi.music.core.auth.AuthProbe.State.ABSENT,
                com.yanchi.music.core.auth.AuthProbe.State.EXPIRED -> true
                else -> false
            }
        }
        // srcTick 一变（导入/移除源配置）就重新取一遍注册表，列表当场变
        val allSources = remember(tick) { SourceRegistry.all() }
        // 哪些 id 带直播能力：同一 id 的直播源与音乐源共用同一个开关，所以不新开一行，
        // 只在原来那一行的类别里补一个「直播」
        val liveIds = remember(tick) { SourceRegistry.allLives().map { it.id }.toSet() }
        val shownSources = allSources.filter { src ->
            val srcOn = toggles[src.id] ?: SourceToggle.isEnabled(src.id)
            (if (onlyEnabled) srcOn else true) &&
                (srcQuery.isBlank() ||
                    src.displayName.contains(srcQuery.trim(), ignoreCase = true) ||
                    src.id.contains(srcQuery.trim(), ignoreCase = true)) &&
            when (srcFilter) {
                "仅未登录" -> needsLoginUnlogged(src.id)
                "音频" -> com.yanchi.music.data.source.MediaKind.AUDIO in src.kinds
                "视频" -> com.yanchi.music.data.source.MediaKind.VIDEO in src.kinds
                "有声书" -> com.yanchi.music.data.source.MediaKind.AUDIOBOOK in src.kinds
                "电台" -> com.yanchi.music.data.source.MediaKind.RADIO in src.kinds
                // 直播能力挂在不看开关的 allLives 上：关掉的源也要能被筛出来，才找得到它在哪开
                "直播" -> liveIds.contains(src.id)
                else -> true
            }
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) {
            if (shownSources.isEmpty()) {
                Text(
                    "这里没有源（关掉「只看已开启」或换个条件试试）",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
            }
            shownSources.forEachIndexed { index, src ->
                val on = toggles[src.id] ?: SourceToggle.isEnabled(src.id)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(src.displayName, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            buildString {
                                // 以前这里对所有源写死「在线 · 直链实时解析」——那是句口气，
                                // 不是事实：要登录才能取流的源在未登录状态下根本拿不到直链。
                                // 现在先问源自己有没有专属说法（`MusicSource.statusLine`），
                                // 它不表态才走按登录态的通用模板。
                                val ownSpec = com.yanchi.music.core.auth.LoginSpecs.every
                                    .firstOrNull { it.sourceId == src.id }
                                val ownState = ownSpec?.let { authStateOf(it, authStates) }
                                    ?: com.yanchi.music.core.auth.AuthProbe.State.UNKNOWN
                                append(
                                    src.statusLine(ownState) ?: run {
                                        // 借登录态的源（夸克分享站）：自己站内没账号，取流全看用户的夸克网盘。
                                        // 这句必须先于 noLoginNote——否则界面还在说「免登录 · 站内无账号」，
                                        // 用户照着点，搜到歌、一播 401，只会认为 App 坏了。
                                        val needs = src.loginViaSource
                                        val spec = if (needs != null)
                                            com.yanchi.music.core.auth.LoginSpecs.every
                                                .firstOrNull { it.sourceId == needs }
                                        else com.yanchi.music.core.auth.LoginSpecs.every
                                            .firstOrNull { it.sourceId == src.id }
                                        val st = spec?.let { authStateOf(it, authStates) }
                                        val who = spec?.displayName ?: needs.orEmpty()
                                        when {
                                            needs != null && st == com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                                "已登录 $who · 转存后取直链"
                                            needs != null && st == com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                                "$who 登录已过期 · 去上方重登"
                                            needs != null && st == com.yanchi.music.core.auth.AuthProbe.State.ABSENT ->
                                                "需登录 $who 才能取流（登录入口见上方）"
                                            needs != null -> "需登录 $who · 登录态未核验"
                                            spec == null ->
                                                com.yanchi.music.core.auth.LoginSpecs.noLoginNote(src.id)
                                                    ?: "免登录 · 直链实时解析"
                                            st == com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                                "已登录 · 直链实时解析"
                                            st == com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                                "登录已过期 · 点账号栏重登后再用"
                                            spec.optional -> "免登录可用 · 登录能解锁 VIP/无损"
                                            else -> "需登录才能取流 · 未登录"
                                        }
                                    }
                                )
                                // 类别标签挪到副标题里：以前它在右侧独占一格，把副标题挤成两行，
                                // 一行源就顶到 100dp 高，三十个源滚半天。一个源可以同时是
                                // 「有声书·电台」（蜻蜓），所以这里是集合不是单选。
                                if (!src.spec.hideKindsLabel) {
                                    append("  ·  ")
                                    append(src.kinds.sortedBy { it.ordinal }.joinToString("·") { it.label })
                                    if (src.id in liveIds) append("·直播")
                                }
                                probeResult[src.id]?.let { append("  ·  "); append(it) }
                            },
                            fontSize = 11.sp,
                            color = probeResult[src.id]?.startsWith("✓")?.let {
                                if (it) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // 这一行单独试一次：跑一条固定关键词，绿=搜到几条、红=为什么不行
                    if (src.canProbe) {
                        Text(
                            text = if (probeResult[src.id]?.startsWith("✓") == true) "重试" else "试一下",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                .clickable(enabled = !probing) {
                                    scope.launch {
                                        val res = io { probeSource(src) }
                                        probeResult = probeResult + (src.id to res)
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Switch(
                        checked = on,
                        onCheckedChange = { checked ->
                            toggles[src.id] = checked
                            SourceToggle.setEnabled(src.id, checked)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = androidx.compose.ui.graphics.Color.White,
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    )
                }
                if (index != shownSources.lastIndex) {
                    Box(Modifier.padding(start = 16.dp).height(1.dp).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant))
                }
            }
        }
}

/** 纯直播源（虎牙、斗鱼、抖音）：不是 `MusicSource`，进不了上面那张表，但开关得在同一页 */
@Composable
internal fun LiveSourcesSection(
    tick: Int,
    toggles: MutableMap<String, Boolean>,
) {
    val allSources = remember(tick) { SourceRegistry.all() }
    val liveOnly = remember(tick) {
        val musicIds = allSources.map { it.id }.toSet()
        SourceRegistry.allLives().filter { it.id !in musicIds }
    }
        // 纯直播源（虎牙、斗鱼）：它们不是 MusicSource，进不了上面那张表，
        // 但用户得在同一个地方能关掉它们——不然「关掉某个站」这件事在直播上做不到。
        // B 站不在这里：它本来就是音乐/视频源，跟直播共用同一个开关，上面那行已经能关。
        if (liveOnly.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                "直播源 · ${liveOnly.size} 个",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                // 显式给色：这块以前没写 color，直接放在 Column 里，
                // 拿到的是 Compose 兜底的 Color.Black，深色底上就是一行几乎看不见的黑字
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
            Text(
                "这几种只有直播能力，不进搜索和热歌池；关掉后直播页只用剩下的源。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                liveOnly.forEachIndexed { index, ls ->
                    val on = toggles[ls.id] ?: SourceToggle.isEnabled(ls.id)
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                ls.liveName, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                buildString {
                                    append("只有直播")
                                    if (!ls.nativePlay) append(" · 取流未接通，进房走网页")
                                    append(" · ${ls.id}")
                                },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = on,
                            onCheckedChange = { checked ->
                                toggles[ls.id] = checked
                                SourceToggle.setEnabled(ls.id, checked)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = androidx.compose.ui.graphics.Color.White,
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        )
                    }
                    if (index != liveOnly.lastIndex) {
                        Box(
                            Modifier.padding(start = 16.dp).height(1.dp).fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        )
                    }
                }
            }
        }
}
