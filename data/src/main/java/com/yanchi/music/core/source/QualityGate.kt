package com.yanchi.music.core.source

import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.LoginSpec
import com.yanchi.music.core.auth.LoginSpecs
import com.yanchi.music.data.model.Quality
import com.yanchi.music.data.source.SourceRegistry

/**
 * 音质菜单的「能不能选」判断。
 *
 * 两条互相独立的限制：
 *  1) 这个源本身支不支持这个档位 —— SourceRegistry 里每个源自己声明的 supportedQualities，
 *     不支持就置灰，别让人点一个只会失败的选项。
 *  2) 高音质要不要登录 —— 只对「有可选登录项」的源成立（网易云/酷我/咪咕/B站），
 *     依据是 LoginSpecs.optionalSpecs；未登录就在档位后面标「需登录 XX 平台」。
 * 这里不猜具体码率：源声明什么就是什么，登录解锁的判定只看有没有可用的登录 Cookie。
 */
object QualityGate {

    fun isSupported(sourceId: String, q: Quality): Boolean =
        SourceRegistry.byId(sourceId)?.supportedQualities()?.contains(q) ?: true

    /** 该源实际能到的最高档，给置灰项做说明用 */
    fun ceiling(sourceId: String): Quality? =
        SourceRegistry.byId(sourceId)?.supportedQualities()?.maxByOrNull { it.rank }

    /** 已登录某平台：CookieStore 里存到了它的关键 Cookie 之一 */
    fun isLoggedIn(spec: LoginSpec): Boolean =
        spec.requiredKeys.any { CookieStore.hasKey(spec.cookieHost, it) }

    /**
     * 这个档位在这个源上是否需要先登录。
     * 只有「有 optional 登录项」的源、且档位到无损及以上才返回 spec；
     * 已登录则返回 null（已经解锁了，不用再提示）。
     */
    fun loginSpecNeeded(sourceId: String, q: Quality): LoginSpec? {
        if (q.rank < Quality.LOSSLESS.rank) return null
        if (!isSupported(sourceId, q)) return null
        val spec = LoginSpecs.optionalSpecs.firstOrNull { it.sourceId == sourceId } ?: return null
        return if (isLoggedIn(spec)) null else spec
    }
}
