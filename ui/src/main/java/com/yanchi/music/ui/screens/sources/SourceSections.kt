package com.yanchi.music.ui.screens.sources

import com.yanchi.music.core.coroutines.io
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.AuthProbe
import com.yanchi.music.core.auth.TokenStore
import com.yanchi.music.core.auth.WebCookieBridge
import com.yanchi.music.core.auth.AuthPort
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.core.auth.LoginSpecs
import com.yanchi.music.core.source.PrimarySource
import com.yanchi.music.core.source.SourceSlot
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.source.MusicSource
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.source.SourceRegistry

/*
 * 内容源页的几段独立区块：登录分组 / 分类主力源 / 主力源单选弹窗。
 *
 * 从 `SourcesScreen.kt`（那一版 1,248 行）搬出来的第一刀：这三块只依赖
 * 「登录态状态表 + 源注册表 + 主力源偏好」，与页面自身的折叠、搜索、探测状态无关，
 * 搬走之后主文件只留页面骨架与探测逻辑，改哪一块不必再翻整屏。
 */

@OptIn(ExperimentalLayoutApi::class)
/**
 * 本地有没有该带的凭据。**这是事实，不是有效性**——以前界面把这一步当成「已登录」，
 * 于是 B 站/抖音这种服务端早已作废的 Cookie 也照样打绿点。
 * 现在判「能不能用」一律走 [AuthProbe]（问站点），这里只回答「有没有」。
 */
internal fun loggedIn(spec: com.yanchi.music.core.auth.LoginSpec): Boolean =
    com.yanchi.music.core.auth.AuthProbe.hasCredentials(spec)

/** 已核验过的状态；没核验过就是 UNKNOWN，界面不许自己脑补成「已登录」 */
internal fun authStateOf(
    spec: com.yanchi.music.core.auth.LoginSpec,
    states: Map<String, com.yanchi.music.core.auth.AuthProbe.Result>,
): com.yanchi.music.core.auth.AuthProbe.State =
    states[spec.sourceId]?.state
        ?: com.yanchi.music.core.auth.AuthProbe.cached(spec.sourceId)?.state
        ?: com.yanchi.music.core.auth.AuthProbe.quickState(spec)

@Composable
internal fun LoginGroup(
    title: String,
    hint: String,
    specs: List<LoginSpec>,
    version: Int,
    authStates: Map<String, com.yanchi.music.core.auth.AuthProbe.Result>,
    authChecking: Boolean,
    onOpenLogin: (LoginSpec) -> Unit,
    onLogoutTick: () -> Unit,
) {
    val ctx = LocalContext.current
    Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground)
    Spacer(Modifier.height(4.dp))
    Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(10.dp))
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) {
        specs.forEachIndexed { index, spec ->
            // 没实现的源不能给个能点的登录页糊弄人：登进去也放不出声，等于空按钮。
            // 例外：standalone（夸克网盘）账号先落地；直播源（虎牙/斗鱼）不在音乐源注册表里
            // 但登录页能开、Cookie 能落地，所以 byId、live、standalone 三者认一个就算实现。
            val impl = SourceRegistry.byId(spec.sourceId) != null ||
                SourceRegistry.live(spec.sourceId) != null || spec.standalone
            // has = 本地有没有凭据（事实）；st = 服务端认不认（问出来的结论）。
            // 只有 st == LOGGED_IN 才敢写「已登录」，其余情况按事实说人话。
            val has = remember(version, spec.sourceId) { loggedIn(spec) }
            val st = authStateOf(spec, authStates)
            val detail = authStates[spec.sourceId]?.detail
                ?: com.yanchi.music.core.auth.AuthProbe.cached(spec.sourceId)?.detail
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = impl) { onOpenLogin(spec) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        spec.displayName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (impl) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                    Text(
                        when {
                            !impl -> "未接入 · 登录了也播不了，先别点"
                            st == com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                (detail ?: "已登录 · 服务端已核验") + " · 点击可重新登录"
                            st == com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                (detail ?: "登录已过期") + " · 点这里重登"
                            st == com.yanchi.music.core.auth.AuthProbe.State.ABSENT ->
                                if (spec.standalone) "未登录 · 点击登录（登进去视频流才取得动）"
                                else "未登录 · 点击登录"
                            authChecking && has -> "核验中…（本地有凭据，正在问站点）"
                            has -> "凭据已保存 · 站点没有免签的验真接口，未核验"
                            else -> "未登录 · 点击登录"
                        },
                        fontSize = 11.sp,
                        color = when {
                            !impl -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            st == com.yanchi.music.core.auth.AuthProbe.State.LOGGED_IN ->
                                MaterialTheme.colorScheme.primary
                            st == com.yanchi.music.core.auth.AuthProbe.State.EXPIRED ->
                                MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (impl && has) {
                    // 把登录态原文复制到剪贴板，方便用户核对或贴给开发者排查
                    // （cookie 等同于登录凭证，只在用户主动点时才复制）
                    Text(
                        "复制",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                val raw = CookieStore.cookieFor(spec.cookieHost).orEmpty()
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                                    as? android.content.ClipboardManager
                                if (raw.isNotBlank() && cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("cookie", raw))
                                    Toast.makeText(ctx, "已复制 ${spec.displayName} 的 Cookie", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(ctx, "这份 Cookie 是空的，请先重新登录", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Text(
                        "退出",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                // 0) 抖音：先让常驻签名页退场再清。它活着的时候页面脚本还在写
                                //    ttwid / s_v_web_id，刚清完就被它补回来，退出等于没退。
                                //    清完 release 一次：罐里已经没有 sessionid，会继续销毁、不重建。
                                if (spec.sourceId == "douyin") {
                                    com.yanchi.music.data.source.douyin.DyWarm.hold("logout")
                                }
                                // 退出 = 真清干净，不是只删一条键：
                                // 1) 按**整个二级域族**清 CookieStore——cookieFor 有「同级域兜底」，
                                //    只删 www.douyin.com 时 live.douyin.com 那份会顶上来，界面照旧写着「凭据已保存」
                                val names = CookieStore.namesOf(spec.cookieHost)
                                CookieStore.clearFamily(spec.cookieHost)
                                CookieStore.clearFamily(spec.loginUrl)
                                // 2) 站点存储里的 token / 响应头（Cookie 之外那半边）
                                TokenStore.clear(spec.sourceId)
                                // 3) 体检结论缓存：不清就还挂着上次「已登录」那句
                                AuthProbe.forget(spec.sourceId)
                                // 4) WebView 自己那份也要过期：不然再打开登录页仍是已登录面貌，
                                //    点一次保存又原样存回来
                                val expired = runCatching {
                                    WebCookieBridge.expire(
                                        android.webkit.CookieManager.getInstance(),
                                        spec.cookieHost,
                                        names,
                                    )
                                }.getOrDefault(0)
                                YLog.i(
                                    "login",
                                    "${spec.sourceId} 退出：清 Cookie ${names.size} 键 · " +
                                        "存储 ${TokenStore.entriesOf(spec.sourceId).size} 项 · WebView 过期 $expired 条",
                                )
                                if (spec.sourceId == "douyin") {
                                    com.yanchi.music.data.source.douyin.DyWarm.release("logout")
                                }
                                Toast.makeText(ctx, "已退出 ${spec.displayName}", Toast.LENGTH_SHORT).show()
                                onLogoutTick()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                if (impl) {
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (index != specs.lastIndex) {
                Box(Modifier.padding(start = 16.dp).height(1.dp).fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant))
            }
        }
    }
}

/**
 * 主力源选择弹窗里的一个候选项。
 *
 * 抽这一层是因为**直播源不是 [com.yanchi.music.data.source.MusicSource]**：
 * 音乐/视频/听书/电台的候选是 MusicSource，直播的是 LiveSource，两套类型但界面长得一样。
 * 把它们都削成 (id, 名字, 开关) 三元组，弹窗只认这个，不用为直播再抄一遍列表。
 */
internal data class SlotPick(val id: String, val name: String, val enabled: Boolean)

/**
 * 分类主力源：音乐 / 视频 / MV / 有声书 / 电台 / 直播，各指定一个站当头。
 *
 * 候选来自 `SourceRegistry.candidates(slot)`（直播走 `allLives()`）——只列真正属于这一类的源，
 * 选不到「这站根本没有这类内容」。
 *
 * 交互换过一版：以前是「点一行 → 就地展开一排胶囊」。音乐一类二十多个候选，展开能把整张卡顶掉半屏，
 * 而且选完还得自己在胶囊里找哪个是当前那个。现在点一行弹一个居中的单选框，一行一个站、右边一个圈。
 * 关掉的站照样列出来但标「已关闭」——得让人看得见自己关了什么，
 * 不然只会觉得「我明明开过这家，列表里怎么没有」。
 * 选完立刻落盘，不设保存按钮：这类偏好改完就该马上生效。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrimarySlots(tick: Int, onChanged: () -> Unit) {
    var open by remember(tick) { mutableStateOf<SourceSlot?>(null) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("分类主力源", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            Text("点一行换", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            "搜索它排第一、热歌开头放它的榜、分类首屏也用它。",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SourceSlot.entries.forEach { slot ->
            // 直播源不是 MusicSource：候选来自 allLives()，显示名是 liveName，其余逻辑一模一样
            val live = slot == SourceSlot.LIVE
            val cands = remember(tick, slot) { if (live) emptyList() else SourceRegistry.candidates(slot) }
            val lives = remember(tick, slot) { if (live) SourceRegistry.allLives() else emptyList() }
            if (cands.isEmpty() && lives.isEmpty()) return@forEach
            val cur = remember(tick, slot) {
                if (live) PrimarySource.of(slot) else SourceRegistry.primary(slot)?.id ?: PrimarySource.of(slot)
            }
            val curName = remember(tick, slot, cur) {
                if (live) SourceRegistry.live(cur)?.liveName ?: cur
                else SourceRegistry.byId(cur)?.displayName ?: cur
            }
            // 指定的那个源被关掉（或被删掉）时会退回同类第一个源，这里必须说出来：
            // 否则用户看到「音乐主力源 = B站」，会以为自己从没选过、设置没保存
            val want = remember(tick, slot) { PrimarySource.of(slot) }
            val fellBack = cur != want
            // 退回来的原因有两种，说法不能混：指定的源「被关了」和「它根本不是这一类的站」
            val wantUsable = remember(tick, slot, want, lives) {
                if (live) lives.any { it.id == want } else cands.any { it.id == want }
            }
            val wantName = remember(tick, slot, want) {
                if (live) SourceRegistry.live(want)?.liveName ?: want
                else SourceRegistry.byId(want)?.displayName ?: want
            }
            Spacer(Modifier.height(9.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { open = slot }
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(slot.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
                Spacer(Modifier.width(10.dp))
                Text(
                    curName +
                        when {
                            !fellBack -> ""
                            wantUsable -> "（指定的「$wantName」没开）"
                            // 典型：旧版本把 B 站设成了音乐主力。B 站能搜到歌但主业是视频，
                            // 现在不再接受它当音乐主力，得把原因写清楚，不然像设置被吞了
                            else -> "（「$wantName」不是${slot.label}站，已改用它）"
                        },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.Rounded.ChevronRight,
                    null,
                    Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    open?.let { slot ->
        SlotPickerDialog(
            slot = slot,
            tick = tick,
            onDismiss = { open = null },
            onPicked = { onChanged(); open = null },
        )
    }
}

/**
 * 选一个站当某一类的主力源。居中的单选框，跟系统设置里那种「选一项 → 关掉」的弹层一个手感。
 *
 * 候选多的类（音乐二十多个）在框内滚动，框本身限高，不让一次铺满整屏；
 * 关着的站不藏，标「已关闭」，选中它也算数——开关在下面列表里，选谁是另一件事。
 */
@Composable
internal fun SlotPickerDialog(
    slot: SourceSlot,
    tick: Int,
    onDismiss: () -> Unit,
    onPicked: () -> Unit,
) {
    val picks: List<SlotPick> = remember(tick, slot) {
        if (slot == SourceSlot.LIVE) {
            SourceRegistry.allLives().map { SlotPick(it.id, it.liveName, SourceToggle.isEnabled(it.id)) }
        } else {
            SourceRegistry.candidates(slot).map { SlotPick(it.id, it.displayName, SourceToggle.isEnabled(it.id)) }
        }
    }
    val cur = remember(tick, slot) {
        if (slot == SourceSlot.LIVE) PrimarySource.of(slot)
        else SourceRegistry.primary(slot)?.id ?: PrimarySource.of(slot)
    }
    val isDef = remember(tick, slot) { PrimarySource.isDefault(slot) }
    val fallbackName = remember(tick, slot) {
        if (slot == SourceSlot.LIVE) SourceRegistry.live(slot.fallback)?.liveName ?: slot.fallback
        else SourceRegistry.byId(slot.fallback)?.displayName ?: slot.fallback
    }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val title = if (slot == SourceSlot.MV) "MV 主力源" else "${slot.label}主力源"

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth(0.84f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    // 吃掉点击，不让它冒到外面的 scrim 上去关框
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {}
                    .padding(top = 20.dp, bottom = 6.dp),
            ) {
                Text(
                    title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (slot == SourceSlot.LIVE) {
                        // 直播没有「热歌榜」，这句照抄音乐那套会让人以为换的是推荐池
                        "推荐流和分区先问这一家；换一家会重拉它的分区树。点一下就会生效。"
                    } else {
                        "搜索排第一、热歌开头放它的榜。点一下就会生效。"
                    },
                    fontSize = 11.sp,
                    color = dim,
                    modifier = Modifier.padding(horizontal = 22.dp),
                )
                Spacer(Modifier.height(12.dp))
                LazyColumn(Modifier.heightIn(max = 372.dp)) {
                    items(picks, key = { it.id }) { pick ->
                        val on = pick.id == cur
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { PrimarySource.set(slot, pick.id); onPicked() }
                                .padding(horizontal = 22.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                pick.name,
                                fontSize = 14.sp,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (on) accent else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (!pick.enabled) {
                                Text("已关闭", fontSize = 10.sp, color = dim)
                                Spacer(Modifier.width(8.dp))
                            }
                            Box(
                                Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .border(1.5.dp, if (on) accent else dim.copy(alpha = 0.45f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (on) Box(Modifier.size(9.dp).clip(CircleShape).background(accent))
                            }
                        }
                        Box(
                            Modifier
                                .padding(start = 22.dp, end = 22.dp)
                                .height(1.dp)
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                if (!isDef) {
                    Text(
                        "恢复默认（$fallbackName）",
                        fontSize = 12.sp,
                        color = dim,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { PrimarySource.reset(slot); onPicked() }
                            .padding(horizontal = 22.dp, vertical = 13.dp),
                    )
                }
                Text(
                    "取消",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                )
            }
        }
    }
}

