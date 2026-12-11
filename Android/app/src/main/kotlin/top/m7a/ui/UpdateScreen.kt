package top.m7a.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.m7a.R
import top.m7a.UpdatePreferences

@Composable
internal fun UpdateScreen(
    installedVersion: String,
    taskBusy: Boolean,
    update: UpdateSnapshot,
    updater: AppUpdater,
    preferences: UpdatePreferences,
    openUrl: (String) -> Unit,
    onBack: () -> Unit,
    /** 打开页面时读一次网络状态，用于「仅 Wi-Fi 下载」的拦截判断。 */
    onWifi: () -> Boolean = { true },
    wifiOnlyDownload: Boolean = false,
) {
    val state = update.state
    val available = state as? UpdateState.Available
    val packageState = available?.packageState
    val release = available?.release ?: (state as? UpdateState.Latest)?.release
    var source by remember(preferences) { mutableStateOf(preferences.fastestMirror ?: preferences.source) }
    var confirmMobile by remember { mutableStateOf(false) }
    var fastest by remember { mutableStateOf(preferences.fastestMirror) }
    var probing by remember { mutableStateOf(false) }

    // 打开更新页时测一次 7 条线路（并发 ≤3、单条 2 秒），把最快的记住并排第一。
    // 低频请求，不常驻、不轮询；测不到就保持原来的顺序。
    LaunchedEffect(Unit) {
        probing = true
        val probe: suspend (UpdateSource) -> Long? = { candidate ->
            withContext(Dispatchers.IO) { measureMirror(candidate) }
        }
        val latencies = probeMirrorLatencies(UpdateSource.entries.toList(), measure = probe)
        val winner = rankMirrors(UpdateSource.entries.toList(), latencies)
            .firstOrNull { latencies.containsKey(it.name) }
        if (winner != null) {
            preferences.fastestMirror = winner
            fastest = winner
            source = winner
        }
        probing = false
    }

    fun download() {
        if (packageState.busy) return
        // 165 MB 的包：移动数据下先问一次，不擅自替用户决定。
        if (wifiOnlyDownload && !onWifi()) {
            confirmMobile = true
            return
        }
        updater.download(source)
    }

    Column(Modifier.fillMaxSize()) {
        SubPageBar(tr(R.string.update_title), onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            UpdateVersionCard(installedVersion, state)
            when (state) {
                UpdateState.CheckFailed -> {
                    val lastDetected = update.detectedVersion
                    val message = if (lastDetected == null) tr(R.string.update_check_failed)
                    else tr(R.string.update_check_failed_cached, lastDetected)
                    Notice(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Tone.ERROR)
                }
                UpdateState.NoAndroidRelease -> Notice(
                    tr(R.string.update_no_android_release), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                else -> Unit
            }
            PanelCard {
                Text(tr(R.string.update_channel), style = MaterialTheme.typography.titleMedium)
                Segmented(
                    UpdateChannel.entries.map { it to tr(it.title) }, update.channel, updater::selectChannel,
                    modifier = Modifier.padding(top = 10.dp),
                    enabled = !packageState.busy,
                )
                if (update.channel == UpdateChannel.BETA) {
                    BodyText(tr(R.string.update_channel_beta_detail), Modifier.padding(top = 8.dp))
                }
            }
            if (packageState !is UpdatePackageState.Ready) {
                val ordered = remember(fastest) {
                    fastest?.let { first -> listOf(first) + UpdateSource.entries.filter { it != first } }
                        ?: UpdateSource.entries.toList()
                }
                UpdateSourcePicker(
                    source = source,
                    select = {
                        source = it
                        preferences.source = it
                    },
                    packageState = packageState,
                    ordered = ordered,
                )
                if (probing) {
                    BodyText(tr(R.string.update_mirror_probing))
                } else {
                    fastest?.let { BodyText(tr(R.string.update_mirror_fastest, tr(it.title))) }
                }
            }
            if (release != null && (available != null || release.notes.isNotBlank())) {
                UpdateNotes(
                    release = release,
                    installedVersion = installedVersion,
                    includePrerelease = update.channel.includesPrerelease,
                    loadHistory = available != null,
                    updater = updater,
                    openUrl = openUrl,
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val targetVersion = release?.version ?: update.detectedVersion
            val releaseUrl = targetVersion?.let(::releasePageUrl) ?: GITHUB_RELEASES_URL
            val context = LocalContext.current
            if (available != null) {
                PackageAction(
                    available, taskBusy, updater::cancelDownload,
                    install = { updater.install(context) }, download = ::download,
                )
                val copyHint = tr(R.string.update_link_copied)
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("APK 下载链接", OSS_APK_URL))
                    Toast.makeText(context, copyHint, Toast.LENGTH_LONG).show()
                }) { Text(tr(R.string.update_copy_link)) }
                TextButton(onClick = { openUrl(releaseUrl) }) { Text(tr(R.string.update_open_github)) }
            } else {
                val checking = state == UpdateState.Checking
                BigActionButton(
                    tr(if (checking) R.string.update_checking else R.string.update_check),
                    { updater.check() }, enabled = !checking, loading = checking,
                )
                TextButton(onClick = { openUrl(releaseUrl) }) { Text(tr(R.string.update_open_github)) }
            }
        }
    }
    if (confirmMobile) {
        AlertDialog(
            onDismissRequest = { confirmMobile = false },
            title = { Text(tr(R.string.update_mobile_data_title)) },
            text = { Text(tr(R.string.update_mobile_data_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmMobile = false
                    updater.download(source)
                }) { Text(tr(R.string.update_mobile_data_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmMobile = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun UpdateVersionCard(installedVersion: String, state: UpdateState) {
    val available = state as? UpdateState.Available
    val scheme = MaterialTheme.colorScheme
    val brand = LocalBrand.current
    val label = when (state) {
        is UpdateState.Available -> R.string.update_available
        is UpdateState.Latest -> if (state.release == null) R.string.update_no_newer_release else R.string.update_latest
        else -> R.string.update_current
    }
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
            .background(Brush.horizontalGradient(listOf(brand.heroStart, brand.heroEnd)))
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(tr(label), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
        Text(available?.release?.version ?: installedVersion, style = MaterialTheme.typography.headlineMedium)
        if (available != null) BodyText(tr(R.string.update_installed, installedVersion))
    }
}

@Composable
private fun UpdateSourcePicker(
    source: UpdateSource,
    select: (UpdateSource) -> Unit,
    packageState: UpdatePackageState?,
    ordered: List<UpdateSource> = UpdateSource.entries.toList(),
) {
    val transferring = packageState.busy
    PanelCard {
        Text(tr(R.string.update_source), style = MaterialTheme.typography.titleMedium)
        BodyText(tr(R.string.update_same_package), Modifier.padding(top = 2.dp))
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ordered.forEach { item ->
                FilterChip(
                    selected = source == item,
                    onClick = { select(item) },
                    label = { Text(tr(item.title)) },
                    enabled = !transferring,
                )
            }
        }
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                tr(when {
                    source == UpdateSource.OSS_ALIYUN -> R.string.update_oss_benefit
                    source.isMirror -> R.string.update_mirror_benefit
                    else -> R.string.update_github_benefit
                }),
                style = MaterialTheme.typography.titleMedium,
            )
            BodyText(tr(when {
                source == UpdateSource.OSS_ALIYUN -> R.string.update_oss_detail
                source.isMirror -> R.string.update_mirror_detail
                else -> R.string.update_github_detail
            }))
            BodyText(tr(R.string.update_oss_notice))
            BodyText(tr(R.string.update_mirror_notice))
        }
    }
}

@Composable
private fun PackageAction(
    available: UpdateState.Available,
    taskBusy: Boolean,
    cancel: () -> Unit,
    install: () -> Unit,
    download: () -> Unit,
) {
    when (val state = available.packageState) {
        is UpdatePackageState.Connecting -> {
            val trying = state.source?.let { tr(R.string.update_trying_source, tr(it.title)) }
                ?: tr(R.string.update_preparing_download)
            BodyText(trying)
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = cancel) { Text(tr(R.string.update_cancel_download)) }
        }
        is UpdatePackageState.Downloading -> {
            val total = state.totalBytes?.takeIf { it > 0 }
            val received = fileSize(state.receivedBytes)
            val progress = if (total == null) received else tr(R.string.update_progress, received, fileSize(total))
            // 显示真正提供字节流的线路 + 实时速度：选中「阿里云直连」不等于实际走的就是它。
            val from = state.source?.let { tr(it.title) }
            var speed by remember(state.source) { mutableStateOf<String?>(null) }
            val sample = remember(state.source) { mutableStateOf<Pair<Long, Long>?>(null) }
            LaunchedEffect(state.receivedBytes) {
                val now = SystemClock.elapsedRealtime()
                val previous = sample.value
                if (previous == null) {
                    sample.value = state.receivedBytes to now
                } else {
                    val elapsed = now - previous.second
                    if (elapsed >= 500) {
                        val kbps = (state.receivedBytes - previous.first) * 1000.0 / elapsed / 1024.0
                        speed = "%.0f KB/s".format(kbps)
                        sample.value = state.receivedBytes to now
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    listOfNotNull(from, tr(R.string.update_downloading)).joinToString(" · "),
                    style = MaterialTheme.typography.titleSmall,
                )
                BodyText(progress)
            }
            speed?.let { BodyText(tr(R.string.update_speed, it)) }
            if (total == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { (state.receivedBytes.toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            TextButton(onClick = cancel) { Text(tr(R.string.update_cancel_download)) }
        }
        UpdatePackageState.Cancelling -> BigActionButton(tr(R.string.update_cancelling), {}, enabled = false, loading = true)
        UpdatePackageState.Verifying -> BigActionButton(tr(R.string.update_verifying), {}, enabled = false, loading = true)
        is UpdatePackageState.Ready -> {
            val hint = when {
                taskBusy -> R.string.update_install_wait
                state.installStatus == InstallStatus.OPENED -> R.string.update_install_confirm
                state.installStatus == InstallStatus.PERMISSION_REQUIRED -> R.string.update_install_permission
                state.installStatus == InstallStatus.FAILED -> R.string.update_install_failed
                else -> R.string.update_ready
            }
            BodyText(tr(hint), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            BigActionButton(tr(R.string.update_install), install, enabled = !taskBusy)
        }
        else -> {
            val size = available.release.sizeBytes?.let { fileSize(it) }
            val failed = state as? UpdatePackageState.DownloadFailed
            if (failed != null) {
                val message = if (failed.attempts > 1) tr(R.string.update_all_channels_failed, failed.attempts)
                else tr(failed.problem.text)
                BodyText(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (failed.tried.isNotEmpty()) {
                    val names = StringBuilder()
                    for (entry in failed.tried) {
                        if (names.isNotEmpty()) names.append(" → ")
                        names.append(tr(entry.title))
                    }
                    BodyText(tr(R.string.update_tried_sources, names.toString()))
                }
            }
            val label = when {
                failed != null -> tr(R.string.update_retry)
                size != null -> tr(R.string.update_download_size, size)
                else -> tr(R.string.update_download)
            }
            BigActionButton(label, download, icon = M7Icons.Download)
        }
    }
}

@Composable
private fun fileSize(bytes: Long) = Formatter.formatShortFileSize(LocalContext.current, bytes)
