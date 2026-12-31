package com.yanchi.music.core.update

import com.yanchi.music.core.json.AppJson
import com.yanchi.music.core.network.Http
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
 * 版本比较只认 tag 尾部的数字（versionCode），不比较 versionName 字符串：
 * 后者带构建时间后缀，字符串比较会把 `0.9.0` 判成比 `0.10.0` 新。
 * 仓库发版流程见 .github/workflows/release.yml，tag 必须是 `vX.Y.Z-code`。
 */
object UpdateChecker {
    private const val REPO = "wanan7379/yanliu-android"
    private val TAG_CODE = Regex("""^v(\d+\.\d+\.\d+)-(\d+)$""")

    /** 无更新、或最新一条不是合规 tag 时返回 null；网络失败抛 [com.yanchi.music.core.source.Fails.network]。 */
    suspend fun latest(currentCode: Int): UpdateInfo? {
        val payload = Http.call(
            url = "https://api.github.com/repos/$REPO/releases/latest",
            headers = mapOf("Accept" to "application/vnd.github+json"),
        ) { resp ->
            if (!resp.isSuccessful) return@call null
            AppJson.decodeFromString<ReleasePayload>(resp.body.string())
        } ?: return null

        val m = TAG_CODE.matchEntire(payload.tag) ?: return null
        val code = m.groupValues[2].toInt()
        if (code <= currentCode) return null
        val asset = payload.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
            ?: return null
        return UpdateInfo(
            tag = payload.tag,
            versionCode = code,
            versionName = m.groupValues[1],
            apkUrl = asset.url,
            sizeBytes = asset.size,
            notes = payload.body,
        )
    }
}
