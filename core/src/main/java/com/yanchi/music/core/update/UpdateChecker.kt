package com.yanchi.music.core.update

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.network.Http
import com.yanchi.music.core.source.Fails
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** GitHub Releases 里的一条发布，只留更新要用的字段。 */
@Serializable
private data class ReleasePayload(
    @SerialName("tag_name") val tag: String = "",
    val body: String = "",
    val assets: List<ReleaseAsset> = emptyList(),
)

@Serializable
private data class ReleaseAsset(
    val name: String = "",
    @SerialName("browser_download_url") val url: String = "",
    val size: Long = 0,
)

/** 一个可装的更新。versionCode 来自 tag 尾部（`v0.27.15-331` → 331）。 */
data class UpdateInfo(
    val tag: String,
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val notes: String,
)

/**
 * 从 GitHub Releases 取最新一版。
 *
 * 两条路：先走 API（能拿到更新说明与包大小），失败再走「/releases/latest 的 302」。
 * 后者是必需的兜底 —— 未登录调 API 每小时只有 60 次配额，用超了直接 403，
 * 而 403 会被误判成「已是最新」，用户就再也不会被提示更新。HTML 那条路没有这个限制。
 *
 * 版本比较只认 tag 尾部的数字：versionName 带构建时间后缀，字符串比较会把 0.9.0 判成比 0.10.0 新。
 */
object UpdateChecker {
    private const val REPO = "wanan7379/yanliu-android"
    private val TAG_CODE = Regex("""^v(\d+)\.(\d+)\.(\d+)-(\d+)$""")

    /** 无更新返回 null；两条路都拿不到 tag 时抛 [com.yanchi.music.core.source.SourceFail]，
     *  免得把「取不到」说成「已是最新」。 */
    suspend fun latest(currentCode: Int): UpdateInfo? {
        val remote = viaApi() ?: viaRedirect()
            ?: throw Fails.network("取不到最新版本信息（接口与页面都没给出 tag）")
        return remote.takeIf { it.versionCode > currentCode }
    }

    /** API 路：403（限流）或字段不合规都返回 null，交给兜底。 */
    private suspend fun viaApi(): UpdateInfo? {
        val payload = Http.call(
            url = "https://api.github.com/repos/$REPO/releases/latest",
            headers = mapOf("Accept" to "application/vnd.github+json"),
        ) { resp ->
            if (!resp.isSuccessful) return@call null
            AppJson.decodeFromString<ReleasePayload>(resp.body.string())
        } ?: return null

        val m = TAG_CODE.matchEntire(payload.tag) ?: return null
        val asset = payload.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
            ?: return null
        return UpdateInfo(
            tag = payload.tag,
            versionCode = m.groupValues[4].toInt(),
            versionName = "${m.groupValues[1]}.${m.groupValues[2]}.${m.groupValues[3]}",
            apkUrl = asset.url,
            sizeBytes = asset.size,
            notes = payload.body,
        )
    }

    /** 兜底路：`/releases/latest` 必 302 到 `/releases/tag/<tag>`，只读 Location 头，不下 HTML。 */
    private suspend fun viaRedirect(): UpdateInfo? {
        val tag = Http.call(
            url = "https://github.com/$REPO/releases/latest",
            followRedirects = false,
        ) { resp ->
            resp.header("Location")?.substringAfterLast("/tag/", "")
        }.orEmpty()
        val m = TAG_CODE.matchEntire(tag) ?: return null
        // 包名由发版流水线固定拼成 yanliu-<tag>.apk（.github/workflows/release.yml）
        val url = "https://github.com/$REPO/releases/download/$tag/yanliu-$tag.apk"
        return UpdateInfo(
            tag = tag,
            versionCode = m.groupValues[4].toInt(),
            versionName = "${m.groupValues[1]}.${m.groupValues[2]}.${m.groupValues[3]}",
            apkUrl = url,
            sizeBytes = sizeOf(url),
            notes = "",
        )
    }

    /** 只为了在对话框里显示「3.9 MB」；拿不到就当未知，不影响下载。 */
    private suspend fun sizeOf(url: String): Long = runCatching {
        Http.call(url, followRedirects = true) { it.body.contentLength() }
    }.getOrDefault(0L)
}
