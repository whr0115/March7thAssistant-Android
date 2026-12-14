package top.m7a.ui

import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection

internal const val ANDROID_ASSET = "March7thAssistant_full_android.apk"
/** 本仓库 Release 实际使用的资产名（上游 CI 与自建 Release 两种命名都要认）。 */
internal const val LEGACY_ANDROID_ASSET = "March7thAssistant_android.apk"
private val ANDROID_ASSETS = setOf(ANDROID_ASSET, LEGACY_ANDROID_ASSET)
private const val PAGE_SIZE = 30

internal data class AndroidRelease(
    val details: UpdateRelease?,
    val draft: Boolean,
    val prerelease: Boolean,
)

/** 按版本号挑选安卓发布，公测通道同时接受正式版。 */
internal fun selectAndroidRelease(releases: List<AndroidRelease>, channel: UpdateChannel): UpdateRelease? =
    releases.asSequence()
        .filterNot { it.draft }
        .mapNotNull { candidate ->
            val details = candidate.details ?: return@mapNotNull null
            val version = UpdateVersion.parse(details.version) ?: return@mapNotNull null
            val prerelease = candidate.prerelease || version.isPrerelease
            if (prerelease && !channel.includesPrerelease) null else version to details
        }
        .maxByOrNull { it.first }
        ?.second

internal object GitHubUpdateReleases {
    private data class Lookup(val release: UpdateRelease?)

    suspend fun latest(channel: UpdateChannel): UpdateRelease? {
        val result = withTimeoutOrNull(12_000L) { Lookup(findLatest(channel)) }
            ?: throw IOException("查找安卓发布超时")
        return result.release
    }

    /** 版本、公告、大小与 SHA-256 只认 GitHub；加速镜像仅参与下载，不参与查版本。 */
    private suspend fun findLatest(channel: UpdateChannel): UpdateRelease? = githubLatest(channel)

    private suspend fun githubLatest(channel: UpdateChannel): UpdateRelease? {
        // 同一发布列表可同时包含只发桌面包的版本，按页寻找包含指定 APK 的发布。
        val candidates = mutableListOf<AndroidRelease>()
        var page = 1
        while (true) {
            val (releases, hasMore) = GitHubUpdateApi.get("/releases", "per_page=$PAGE_SIZE&page=$page") { body ->
                val entries = JSONArray(body)
                val releases = (0 until entries.length()).map { androidRelease(entries.getJSONObject(it)) }
                releases to (entries.length() == PAGE_SIZE)
            }
            candidates.addAll(releases)
            // 公测选择也要覆盖可能在后一页发布的正式版。
            val stable = selectAndroidRelease(candidates, UpdateChannel.STABLE)
            if (stable != null || !hasMore) {
                return if (channel.includesPrerelease) selectAndroidRelease(candidates, channel) else stable
            }
            page++
        }
    }

    private fun androidRelease(entry: JSONObject): AndroidRelease {
        val version = entry.getString("tag_name")
        require(version.isNotBlank())
        val assets = entry.getJSONArray("assets")
        val apk = (0 until assets.length()).asSequence().mapNotNull(assets::optJSONObject)
            .firstOrNull { it.optString("name") in ANDROID_ASSETS && it.optLong("size") > 0 }
        val details = apk?.let {
            val publishedOn = entry.optString("published_at").takeIf(String::isNotBlank)?.let { published ->
                runCatching { Instant.parse(published).atZone(ZoneId.systemDefault()).toLocalDate() }.getOrNull()
            }
            UpdateRelease(
                version, publishedOn, entry.optString("body", ""), it.getLong("size"),
                normalizeUpdateSha256(it.optString("digest")),
                assetName = it.optString("name"),
            )
        }
        return AndroidRelease(
            details, draft = entry.optBoolean("draft"), prerelease = entry.optBoolean("prerelease"),
        )
    }
}

/**
 * 同一份 GitHub Release 资产：加速镜像在原始 URL 前加代理前缀；
 * 阿里云直连是维护者手动上传的同名副本，由维护者保证永远是最新版。
 * 因此这条线路不拿 GitHub 的大小 / SHA-256 去核，大小按响应自己算，读完即安装。
 */
internal fun githubApkDownload(release: UpdateRelease, source: UpdateSource = UpdateSource.GITHUB): ApkDownload {
    if (source == UpdateSource.OSS_ALIYUN) {
        return apkDownload(OSS_APK_URL, -1L, updateCacheKey(release), verified = false)
    }
    val version = URI(null, null, "/${release.version}", null).rawPath.substring(1)
    val asset = release.assetName?.takeIf { it in ANDROID_ASSETS } ?: ANDROID_ASSET
    val direct = "${GITHUB_RELEASES_URL}/download/$version/$asset"
    return apkDownload(
        if (source.isMirror) source.prefix + direct else direct,
        release.sizeBytes ?: 0L, release.sha256.orEmpty(),
    )
}
