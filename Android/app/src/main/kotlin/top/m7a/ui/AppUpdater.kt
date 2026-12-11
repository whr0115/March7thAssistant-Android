package top.m7a.ui

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import top.m7a.R
import java.time.LocalDate

/** 版本发布仍只认本仓库的 GitHub Releases；下载线路额外包含一份国内直连副本。 */
internal const val GITHUB_RELEASES_URL = "https://github.com/whr0115/March7thAssistant-Android/releases"

/** 维护者自己上传到阿里云 OSS 的同一份 APK；用 .whr 后缀绕开 OSS 默认域名对 .apk 的分发限制，发新版时同名覆盖。 */
internal const val OSS_APK_URL =
    "https://whrlzy.oss-cn-qingdao.aliyuncs.com/March7thAssistant_android.whr"
internal const val OSS_PROBE_URL = "https://whrlzy.oss-cn-qingdao.aliyuncs.com/"

/**
 * 下载线路。OSS_ALIYUN 是国内直连副本，GITHUB 为官方直连，其余是免费加速镜像。
 * 查版本、公告、大小与 SHA-256 始终走 GitHub API，下载线路只提供字节流。
 * 每条线路拿到的包都会用 GitHub 给的 SHA-256 / 大小 / 版本 / 签名校验，
 * 因此国内直连上若还是旧包，会自动回退，不会装错版本。
 */
internal enum class UpdateSource(
    val title: Int,
    val openLabel: Int,
    val pageUrl: String = GITHUB_RELEASES_URL,
    val prefix: String = "",
) {
    GITHUB(R.string.update_github, R.string.update_open_github),
    OSS_ALIYUN(R.string.update_oss_aliyun, R.string.update_open_github),
    MIRROR_GHPROXY_NET(R.string.update_mirror_ghproxy_net, R.string.update_open_github, prefix = "https://ghproxy.net/"),
    MIRROR_GH_PROXY_COM(R.string.update_mirror_gh_proxy_com, R.string.update_open_github, prefix = "https://gh-proxy.com/"),
    MIRROR_GHFAST_TOP(R.string.update_mirror_ghfast_top, R.string.update_open_github, prefix = "https://ghfast.top/"),
    MIRROR_GHPROXY_CN(R.string.update_mirror_ghproxy_cn, R.string.update_open_github, prefix = "https://ghproxy.cn/"),
    MIRROR_GITMIRROR(R.string.update_mirror_gitmirror, R.string.update_open_github, prefix = "https://hub.gitmirror.com/"),
    MIRROR_MOEYY(R.string.update_mirror_moeyy, R.string.update_open_github, prefix = "https://github.moeyy.xyz/"),
    MIRROR_LLKK(R.string.update_mirror_llkk, R.string.update_open_github, prefix = "https://gh.llkk.cc/"),
    ;

    val isMirror: Boolean get() = prefix.isNotEmpty()
    /** 反向代理的 Range / 206 行为不可靠；GitHub 与 OSS 都支持可校验的断点续传。 */
    val resumable: Boolean get() = !isMirror
}

/**
 * 国内直连永远先试；用户选的线路决定后续回退顺序，最后回到 GitHub 官方直连。
 * 抽成纯函数便于单测，也避免每次改动下载逻辑都漏掉「阿里云优先」。
 */
internal fun downloadOrder(source: UpdateSource): List<UpdateSource> = buildList {
    add(UpdateSource.OSS_ALIYUN)
    add(source)
    UpdateSource.entries.filter { it.isMirror && it != source }.forEach(::add)
    add(UpdateSource.GITHUB)
}.distinct()

internal fun releasePageUrl(version: String): String = "${GITHUB_RELEASES_URL}/tag/${encodeVersion(version)}"

/**
 * 自动检查到新版本时是否弹「要不要更新」。只在主页面、任务空闲时提示；
 * dismissedVersion 是用户点过「取消」的版本，同一版本不再重复弹。
 */
internal fun shouldPromptUpdate(
    state: UpdateState,
    onMainScreen: Boolean,
    taskBusy: Boolean,
    dismissedVersion: String?,
): String? {
    val available = state as? UpdateState.Available ?: return null
    if (!onMainScreen || taskBusy) return null
    return available.release.version.takeIf { it != dismissedVersion }
}

internal enum class UpdateChannel(val title: Int) {
    STABLE(R.string.update_channel_stable),
    BETA(R.string.update_channel_beta),
    ;

    val includesPrerelease: Boolean get() = this == BETA
}

internal data class UpdateRelease(
    val version: String,
    val publishedOn: LocalDate?,
    val notes: String,
    val sizeBytes: Long?,
    val sha256: String? = null,
    val assetName: String? = null,
)

internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object CheckFailed : UpdateState
    data object NoAndroidRelease : UpdateState
    data class Latest(val release: UpdateRelease?) : UpdateState
    data class Available(
        val release: UpdateRelease,
        val packageState: UpdatePackageState = UpdatePackageState.Idle,
    ) : UpdateState
}

internal sealed interface UpdatePackageState {
    data object Idle : UpdatePackageState
    /** source 为当前正在尝试的线路，失败自动换下一条时会更新。 */
    data class Connecting(val source: UpdateSource? = null) : UpdatePackageState
    /** source 是当前真正提供字节流的线路，不是用户选中的那一条。 */
    data class Downloading(
        val receivedBytes: Long,
        val totalBytes: Long?,
        val source: UpdateSource? = null,
    ) : UpdatePackageState
    data object Verifying : UpdatePackageState
    data object Cancelling : UpdatePackageState
    data class DownloadFailed(
        val source: UpdateSource?,
        val problem: UpdateProblem = UpdateProblem.NETWORK,
        val attempts: Int = 1,
        /** 实际依次尝试过的线路，用于告诉用户阿里云直连到底有没有命中。 */
        val tried: List<UpdateSource> = emptyList(),
    ) : UpdatePackageState
    data class Ready(val installStatus: InstallStatus = InstallStatus.READY) : UpdatePackageState
}

internal val UpdatePackageState?.busy: Boolean
    get() = this is UpdatePackageState.Connecting || this is UpdatePackageState.Downloading ||
        this == UpdatePackageState.Verifying || this == UpdatePackageState.Cancelling

internal enum class InstallStatus { READY, PERMISSION_REQUIRED, OPENED, FAILED }

internal enum class UpdateProblem(val text: Int) {
    NETWORK(R.string.update_download_failed),
    PACKAGE(R.string.update_bad_package),
    SPACE(R.string.update_space_required),
}

/** 查询确定目标版本，切换下载线路时继续使用同一版本的公告。 */
internal interface UpdateChecker {
    val snapshot: StateFlow<UpdateSnapshot>
    fun check(automatic: Boolean = false)
    fun selectChannel(channel: UpdateChannel)
}

internal interface AppUpdater : UpdateChecker {
    suspend fun loadHistory(installedVersion: String, release: UpdateRelease, includePrerelease: Boolean): UpdateHistory =
        GitHubUpdateHistory.load(installedVersion, release, includePrerelease)

    fun download(source: UpdateSource)
    fun cancelDownload()
    fun install(context: Context)
}
