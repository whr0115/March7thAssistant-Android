package top.m7a.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.m7a.TaskController
import java.io.File
import java.net.URI
import javax.net.ssl.HttpsURLConnection

class UpdateApkProvider : FileProvider()

internal fun apkInstallIntent(context: Context, apk: File): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.update-apk", apk)
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        clipData = ClipData.newRawUri(apk.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal fun unknownApkSourcesIntent(context: Context) =
    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

internal class AndroidAppUpdater(
    private val scope: CoroutineScope,
    private val checker: UpdateCheckController,
    private val packages: UpdateApkStore,
    private val resolveApk: suspend (UpdateRelease, UpdateSource) -> ApkDownload = ::resolveUpdateApk,
    private val openConnection: (URI) -> HttpsURLConnection = ::openApkConnection,
) : AppUpdater, UpdateChecker by checker {
    private var transfer: Job? = null

    /** 镜像站随时可能失效：从用户选中的线路开始，依次尝试所有镜像，最后回到 GitHub 直连。 */
    override fun download(source: UpdateSource) {
        val available = snapshot.value.state as? UpdateState.Available ?: return
        if (available.packageState.busy || available.packageState is UpdatePackageState.Ready) return
        val order = buildList {
            add(source)
            UpdateSource.entries.filter { it.isMirror && it != source }.forEach(::add)
            add(UpdateSource.GITHUB)
        }.distinct()
        transfer = scope.launch {
            val result = try {
                var lastProblem = UpdateProblem.NETWORK
                var ready: UpdatePackageState? = null
                for (candidate in order) {
                    ensureActive()
                    checker.updatePackageState(UpdatePackageState.Connecting(candidate))
                    try {
                        val apk = resolveApk(available.release, candidate)
                        packages.download(available.release, apk, candidate, openConnection) { state ->
                            withContext(Dispatchers.Main.immediate) { checker.updatePackageState(state) }
                        }
                        ready = UpdatePackageState.Ready()
                        break
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: UpdateException) {
                        lastProblem = error.problem
                    } catch (_: Exception) {
                        lastProblem = UpdateProblem.NETWORK
                    }
                }
                ready ?: UpdatePackageState.DownloadFailed(order.lastOrNull(), lastProblem, order.size)
            } catch (error: CancellationException) {
                throw error
            }
            ensureActive()
            checker.updatePackageState(result)
        }
    }

    override fun cancelDownload() {
        val job = transfer ?: return
        val phase = (snapshot.value.state as? UpdateState.Available)?.packageState
        if (!job.isActive || !phase.busy || phase == UpdatePackageState.Cancelling) return
        checker.updatePackageState(UpdatePackageState.Cancelling)
        scope.launch {
            job.cancelAndJoin()
            checker.updatePackageState(UpdatePackageState.Idle)
        }
    }

    override fun install(context: Context) {
        val available = snapshot.value.state as? UpdateState.Available ?: return
        if (available.packageState !is UpdatePackageState.Ready || TaskController.get(context).state.value.busy) return
        val manager = context.packageManager
        try {
            if (!manager.canRequestPackageInstalls()) {
                context.startActivity(unknownApkSourcesIntent(context))
                checker.updatePackageState(UpdatePackageState.Ready(InstallStatus.PERMISSION_REQUIRED))
                return
            }
        } catch (_: Exception) {
            checker.updatePackageState(UpdatePackageState.Ready(InstallStatus.FAILED))
            return
        }

        checker.updatePackageState(UpdatePackageState.Verifying)
        scope.launch {
            val apk = try {
                packages.verifiedApk(available.release)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                checker.updatePackageState(UpdatePackageState.DownloadFailed(null, UpdateProblem.PACKAGE))
                return@launch
            }
            if (TaskController.get(context).state.value.busy) {
                checker.updatePackageState(UpdatePackageState.Ready())
                return@launch
            }
            val status = try {
                context.startActivity(apkInstallIntent(context, apk))
                InstallStatus.OPENED
            } catch (_: Exception) {
                InstallStatus.FAILED
            }
            checker.updatePackageState(UpdatePackageState.Ready(status))
        }
    }
}

private suspend fun resolveUpdateApk(release: UpdateRelease, source: UpdateSource): ApkDownload =
    githubApkDownload(release, source)
