package com.yanchi.music.data.local

import android.content.Context
import android.content.SharedPreferences
import com.yanchi.music.core.json.AppJson
import com.yanchi.music.data.live.LiveFollowRules
import com.yanchi.music.data.model.LiveRoom
import com.yanchi.music.data.source.LiveState
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class LiveFollow(
    val roomId: String,
    val sourceId: String = "bilibili",
    val uid: Long = 0L,
    val anchor: String = "",
    val title: String = "",
    val cover: String = "",
    val avatar: String = "",
    val area: String = "",
    /** 最近一次观测到开播（OFF→ON）的时间；0 = 还没观测到 */
    val lastLiveAt: Long = 0L,
    /** 最近一次轮询到的状态：null = 还没问过，不能拿它当 OFF */
    val live: Boolean? = null,
    /** 最近一次问到的在播态：`ON`/`OFF`/`ROUND`，空 = 还没问到 */
    val liveStatus: String = "",
    /** 本场真实开播时间（epoch ms）；0 = 不知道 / 未开播 */
    val startedAt: Long = 0L,
) {
    val key: String get() = LiveFollowRules.key(sourceId, roomId)

    fun toRoom(): LiveRoom = LiveRoom(
        id = roomId,
        uid = uid,
        title = title,
        anchor = anchor,
        avatar = avatar,
        cover = cover,
        area = area,
        sourceId = sourceId,
        liveStatus = liveStatus.ifBlank {
            when (live) {
                true -> LiveRoom.STATUS_ON
                false -> LiveRoom.STATUS_OFF
                null -> ""
            }
        },
        startedAt = startedAt,
    )
}

private val FOLLOW_LIST_SERIALIZER = ListSerializer(LiveFollow.serializer())

internal fun encodeFollowList(list: List<LiveFollow>): String =
    AppJson.encodeToString(FOLLOW_LIST_SERIALIZER, list)

internal fun decodeFollowList(raw: String?): List<LiveFollow> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching { AppJson.decodeFromString(FOLLOW_LIST_SERIALIZER, raw) }
        .getOrDefault(emptyList())
        .filter { it.roomId.isNotBlank() && it.sourceId.isNotBlank() }
        .distinctBy { it.key }
}

/**
 * 「我关注的」本地表。
 *
 * 先落本地再 best-effort 同步站点：没有登录、源不支持关注、网络失败都不影响
 * 关注列表可用；站点列表回来时再补上远端关注和较新的主播名/封面。
 */
object LiveFollows {
    private const val PREFS = "yanting_live_follows"
    private const val KEY = "follows_json"

    private lateinit var prefs: SharedPreferences

    /** 本进程里刚取消关注的 key：站点同步失败时，别让下一次远端刷新把它又带回来 */
    private val unfollowed = HashSet<String>()

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun all(): List<LiveFollow> {
        if (!::prefs.isInitialized) return emptyList()
        return decodeFollowList(prefs.getString(KEY, null))
    }

    fun rooms(): List<LiveRoom> = all().map { it.toRoom() }

    fun keys(): Set<String> = all().map { it.key }.toSet()

    /** 只返回已经明确问过状态的房间（true/false）；没问过的 key 不出现 */
    fun liveFlags(): Map<String, Boolean> = all()
        .mapNotNull { f -> f.live?.let { f.key to it } }
        .toMap()

    /**
     * 关注 / 取消关注，只动本地表并立刻落盘。
     * @return 操作后是否处于关注状态
     */
    fun set(room: LiveRoom, on: Boolean): Boolean {
        val k = LiveFollowRules.key(room)
        val cur = all().toMutableList()
        if (!on) {
            cur.removeAll { it.key == k }
            unfollowed += k
            write(cur)
            return false
        }
        unfollowed -= k
        val idx = cur.indexOfFirst { it.key == k }
        val old = cur.getOrNull(idx)
        val rec = LiveFollow(
            roomId = room.id,
            sourceId = room.sourceId,
            uid = room.uid.takeIf { it > 0L } ?: old?.uid ?: 0L,
            anchor = room.anchor.ifBlank { old?.anchor.orEmpty() },
            title = room.title.ifBlank { old?.title.orEmpty() },
            cover = room.cover.ifBlank { old?.cover.orEmpty() },
            avatar = room.avatar.ifBlank { old?.avatar.orEmpty() },
            area = room.area.ifBlank { old?.area.orEmpty() },
            lastLiveAt = old?.lastLiveAt ?: 0L,
            live = old?.live,
            liveStatus = room.liveStatus.ifBlank { old?.liveStatus.orEmpty() },
            startedAt = room.startedAt.takeIf { it > 0L } ?: old?.startedAt ?: 0L,
        )
        if (idx >= 0) cur[idx] = rec else cur.add(0, rec)
        write(cur)
        return true
    }

    /**
     * 站点关注列表回来：只补远端新增和刷新非空元数据，不删本地独有的条目
     * （站点没登录 / 源不支持关注时，本地关注仍要保留）。
     *
     * @return 合并后用于界面展示的列表
     */
    fun syncRemote(remote: List<LiveRoom>): List<LiveRoom> {
        val current = all()
        val usable = remote.filter { LiveFollowRules.key(it) !in unfollowed }
        val merged = LiveFollowRules.merge(current.map { it.toRoom() }, usable)
        val byKey = current.associateBy { it.key }.toMutableMap()
        val next = ArrayList<LiveFollow>(merged.size)
        for (room in merged) {
            val k = LiveFollowRules.key(room)
            val old = byKey[k]
            next += if (old == null) {
                LiveFollow(
                    roomId = room.id,
                    sourceId = room.sourceId,
                    uid = room.uid,
                    anchor = room.anchor,
                    title = room.title,
                    cover = room.cover,
                    avatar = room.avatar,
                    area = room.area,
                    liveStatus = room.liveStatus,
                    startedAt = room.startedAt,
                )
            } else {
                old.copy(
                    uid = room.uid.takeIf { it > 0L } ?: old.uid,
                    anchor = room.anchor.ifBlank { old.anchor },
                    title = room.title.ifBlank { old.title },
                    cover = room.cover.ifBlank { old.cover },
                    avatar = room.avatar.ifBlank { old.avatar },
                    area = room.area.ifBlank { old.area },
                    liveStatus = room.liveStatus.ifBlank { old.liveStatus },
                    startedAt = when {
                        room.startedAt > 0L -> room.startedAt
                        room.liveStatus.isNotBlank() && room.liveStatus != LiveRoom.STATUS_ON -> 0L
                        else -> old.startedAt
                    },
                )
            }
        }
        write(next)
        return next.map { it.toRoom() }
    }

    /**
     * 每轮轮询只把问到的状态写回；`started` 里的条目顺手记下开播时间。
     * `states` 里带真实开播时间与 `ROUND` 等细分状态（可选，老调用不传就按布尔推 ON/OFF）。
     * 没问到的（null）保持原状，不误判成下播。
     * @return 是否有条目发生变化（调用方据此决定要不要刷新界面）
     */
    fun noteLive(
        flags: Map<String, Boolean>,
        started: Set<String>,
        now: Long,
        states: Map<String, LiveState> = emptyMap(),
    ): Boolean {
        if (flags.isEmpty()) return false
        val cur = all()
        var changed = false
        val next = cur.map { f ->
            val nowLive = flags[f.key] ?: return@map f
            val st = states[f.key]
            val status = st?.liveStatus?.takeIf { it.isNotBlank() } ?: when (nowLive) {
                true -> LiveRoom.STATUS_ON
                false -> LiveRoom.STATUS_OFF
            }
            val last = if (nowLive && (f.key in started || f.lastLiveAt == 0L)) now else f.lastLiveAt
            val startedAt = when {
                nowLive && st != null && st.startedAt > 0L -> st.startedAt
                nowLive -> f.startedAt
                else -> 0L
            }
            if (f.live == nowLive && f.lastLiveAt == last &&
                f.liveStatus == status && f.startedAt == startedAt
            ) {
                return@map f
            }
            changed = true
            f.copy(live = nowLive, lastLiveAt = last, liveStatus = status, startedAt = startedAt)
        }
        if (changed) write(next)
        return changed
    }

    private fun write(list: List<LiveFollow>) {
        prefs.edit().putString(KEY, encodeFollowList(list)).apply()
    }
}
