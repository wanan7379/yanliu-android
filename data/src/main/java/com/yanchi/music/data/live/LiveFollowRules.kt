package com.yanchi.music.data.live

import com.yanchi.music.data.model.LiveRoom

/**
 * 关注列表的纯规则：key 口径、开播边沿判定、站点列表与本地表的合并。
 *
 * 不碰 SharedPreferences / 网络，JVM 单测可以直接覆盖。
 */
object LiveFollowRules {

    fun key(sourceId: String, roomId: String): String = "$sourceId:$roomId"

    fun key(room: LiveRoom): String = key(room.sourceId, room.id)

    /**
     * 找出「上一轮明确是 OFF、这一轮是 ON」的房间。
     *
     * 上一轮没有记录（新关注 / 刚装好 / 进程第一次轮询）时不算开播：
     * 否则关注一个正在播的主播会立刻误弹「开播了」。先把状态基线记下来，
     * 之后真正从 OFF 变 ON 才提醒一次。
     */
    fun started(previous: Map<String, Boolean>, current: Map<String, Boolean>): Set<String> =
        current.filter { (k, now) -> now && previous[k] == false }.keys

    /**
     * 本地关注表在前（不依赖站点也要能显示），站点列表只做两件事：
     * 同 key 的点用非空字段刷新元数据，本地没有的追到后面。
     */
    fun merge(local: List<LiveRoom>, remote: List<LiveRoom>): List<LiveRoom> {
        val remoteByKey = LinkedHashMap<String, LiveRoom>()
        remote.forEach { remoteByKey.putIfAbsent(key(it), it) }
        val out = ArrayList<LiveRoom>(local.size + remote.size)
        val seen = HashSet<String>()
        local.forEach { room ->
            val k = key(room)
            if (!seen.add(k)) return@forEach
            val fresh = remoteByKey[k]
            out += if (fresh == null) room else room.copy(
                uid = fresh.uid.takeIf { it > 0L } ?: room.uid,
                title = fresh.title.ifBlank { room.title },
                anchor = fresh.anchor.ifBlank { room.anchor },
                avatar = fresh.avatar.ifBlank { room.avatar },
                cover = fresh.cover.ifBlank { room.cover },
                online = fresh.online.takeIf { it > 0L } ?: room.online,
                watched = fresh.watched.takeIf { it > 0L } ?: room.watched,
                area = fresh.area.ifBlank { room.area },
                liveStatus = fresh.liveStatus.ifBlank { room.liveStatus },
                startedAt = when {
                    fresh.startedAt > 0L -> fresh.startedAt
                    fresh.liveStatus.isNotBlank() && fresh.liveStatus != LiveRoom.STATUS_ON -> 0L
                    else -> room.startedAt
                },
            )
        }
        remote.forEach { room ->
            if (seen.add(key(room))) out += room
        }
        return out
    }
}
