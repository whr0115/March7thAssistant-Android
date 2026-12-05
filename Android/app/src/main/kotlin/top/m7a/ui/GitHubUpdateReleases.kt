package top.m7a.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection

internal const val ANDROID_ASSET = "March7thAssistant_full_android.apk"
/** 二改早期在 Gitee 发布时用的短文件名，兼容旧 release 资产。 */
private const val GITEE_LEGACY_ASSET = "March7thAssistant_android.apk"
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

    /** 同时查询 Gitee 和 GitHub 两个自建仓库，取版本较新的一个；单个源失败不影响另一个。 */
    private suspend fun findLatest(channel: UpdateChannel): UpdateRelease? {
        val gitee = runCatching { GiteeUpdateReleases.latest(channel) }.getOrNull()
        val github = runCatching { githubLatest(channel) }.getOrNull()
        if (gitee == null && github == null) throw IOException("无法读取发布信息")
        // Gitee 资产不带 size / digest，同版本优先用 GitHub 元数据做下载校验。
        return listOfNotNull(gitee, github).maxWithOrNull(
            compareBy<UpdateRelease> { UpdateVersion.parse(it.version) }
                .thenBy { it.sizeBytes != null },
        )
    }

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
            .firstOrNull { it.optString("name") == ANDROID_ASSET && it.optLong("size") > 0 }
        val details = apk?.let {
            val publishedOn = entry.optString("published_at").takeIf(String::isNotBlank)?.let { published ->
                runCatching { Instant.parse(published).atZone(ZoneId.systemDefault()).toLocalDate() }.getOrNull()
            }
            UpdateRelease(
                version, publishedOn, entry.optString("body", ""), it.getLong("size"),
                normalizeUpdateSha256(it.optString("digest")),
            )
        }
        return AndroidRelease(
            details, draft = entry.optBoolean("draft"), prerelease = entry.optBoolean("prerelease"),
        )
    }
}

internal object GiteeUpdateReleases {
    suspend fun latest(channel: UpdateChannel): UpdateRelease? {
        val candidates = mutableListOf<AndroidRelease>()
        var page = 1
        while (true) {
            val entries = JSONArray(GiteeUpdateApi.getReleases(page))
            val releases = (0 until entries.length()).map { androidRelease(entries.getJSONObject(it)) }
            candidates.addAll(releases)
            val stable = selectAndroidRelease(candidates, UpdateChannel.STABLE)
            if (stable != null || entries.length() < PAGE_SIZE) {
                return if (channel.includesPrerelease) selectAndroidRelease(candidates, channel) else stable
            }
            page++
        }
    }

    private fun androidRelease(entry: JSONObject): AndroidRelease {
        val version = entry.optString("tag_name")
        val assets = entry.optJSONArray("assets") ?: JSONArray()
        val apk = (0 until assets.length()).asSequence().mapNotNull(assets::optJSONObject)
            .firstOrNull { it.optString("name") == ANDROID_ASSET || it.optString("name") == GITEE_LEGACY_ASSET }
        val details = apk?.let {
            val publishedOn = entry.optString("created_at").takeIf(String::isNotBlank)?.let { created ->
                runCatching {
                    OffsetDateTime.parse(created).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate()
                }.getOrNull()
            }
            // Gitee 资产不带 size / digest，下载校验元数据由 findLatest 合并的 GitHub 信息提供。
            UpdateRelease(
                version, publishedOn, entry.optString("body", ""), null,
                assetName = it.optString("name"),
            )
        }
        return AndroidRelease(
            details, draft = entry.optBoolean("draft"), prerelease = entry.optBoolean("prerelease"),
        )
    }
}

/** Gitee 的公开 Release 接口，不带鉴权，只用于发现新版本。 */
internal object GiteeUpdateApi {
    private const val REPOSITORY = "/repos/wwhhrr0115/March7thAssistant-Android/releases"
    private const val MAX_BYTES = 2 * 1024 * 1024

    suspend fun getReleases(page: Int): String = withContext(Dispatchers.IO) {
        val connection = URI("https://gitee.com/api/v5$REPOSITORY?per_page=$PAGE_SIZE&page=$page")
            .toURL().openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 2_000
            connection.readTimeout = 3_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "March7thAssistant-Android")
            if (connection.responseCode != 200) throw IOException("Gitee 发布接口 HTTP ${connection.responseCode}")
            val body = connection.inputStream.use { it.readBytes() }
            require(body.size <= MAX_BYTES) { "Gitee 发布响应过大" }
            body.decodeToString(throwOnInvalidSequence = true)
        } finally {
            connection.disconnect()
        }
    }
}

internal fun githubApkDownload(release: UpdateRelease): ApkDownload {
    val version = URI(null, null, "/${release.version}", null).rawPath.substring(1)
    return apkDownload(
        "${UpdateSource.GITHUB.pageUrl}/download/$version/${release.assetName ?: ANDROID_ASSET}",
        release.sizeBytes ?: 0L, release.sha256.orEmpty(),
    )
}

/** Gitee release 资产不带 size / digest，下载所需的元数据来自 findLatest 合并的 GitHub 信息。 */
internal fun giteeApkDownload(release: UpdateRelease): ApkDownload {
    val version = URI(null, null, "/${release.version}", null).rawPath.substring(1)
    return apkDownload(
        "${UpdateSource.GITEE.pageUrl}/download/$version/${release.assetName ?: ANDROID_ASSET}",
        release.sizeBytes ?: 0L, release.sha256.orEmpty(),
    )
}
