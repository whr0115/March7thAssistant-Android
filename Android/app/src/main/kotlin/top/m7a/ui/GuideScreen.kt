package top.m7a.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.m7a.BundledShizuku
import top.m7a.GuideMethod
import top.m7a.PermissionState
import top.m7a.Privilege
import top.m7a.R
import top.m7a.TaskState
import top.m7a.WirelessLog
import top.m7a.WirelessPairing
import top.m7a.WirelessPairingService
import top.m7a.WirelessPhase
import top.m7a.ZakoPhase
import top.m7a.ZakoState
import top.m7a.bundledShizukuForSdk

@Composable
internal fun GuideScreen(state: TaskState, device: DeviceInfo, actions: AppActions, navigator: Navigator) {
    val ready = state.permission == PermissionState.READY
    Column(Modifier.fillMaxSize()) {
        SubPageBar(tr(R.string.guide_title), navigator.back)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BodyText(tr(R.string.guide_intro), Modifier.padding(horizontal = 4.dp))
            BodyText(tr(R.string.guide_method_auto_hint), Modifier.padding(horizontal = 4.dp))
            // Android 11 以下、或没有 Wi-Fi 硬件的机器不支持无线调试，直接把这档藏起来。
            val methods = orderedMethods(state, device)
            val shown = state.method.takeIf { it in methods } ?: methods.first()
            Segmented(
                methods.map { it to tr(it.label) },
                shown, actions.selectMethod, enabled = !state.busy,
            )
            if (!device.wirelessDebuggingSupported) {
                Notice(tr(R.string.wireless_unsupported, device.release), tone = Tone.WARNING)
            }
            if (state.busy) {
                Notice(tr(R.string.guide_locked), tone = Tone.WARNING)
            }
            PanelCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        tr(when (shown) {
                            GuideMethod.SHIZUKU -> R.string.guide_shizuku_heading
                            GuideMethod.WIRELESS -> R.string.guide_wireless_heading
                            GuideMethod.ROOT -> R.string.guide_root_heading
                            GuideMethod.COMMAND -> R.string.guide_adb_direct_heading
                        }),
                        Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    )
                    StatusPill(
                        tr(permissionLabel(state.privilege, state.permission)),
                        if (ready) Tone.SUCCESS else Tone.WARNING,
                    )
                }
                BodyText(
                    tr(when (shown) {
                        GuideMethod.SHIZUKU -> R.string.guide_shizuku_about
                        GuideMethod.WIRELESS -> R.string.guide_wireless_about
                        GuideMethod.ROOT -> R.string.guide_root_about
                        GuideMethod.COMMAND -> R.string.guide_adb_direct_about
                    }),
                    Modifier.padding(top = 4.dp, bottom = 16.dp),
                )
                when (shown) {
                    GuideMethod.SHIZUKU -> ShizukuSteps(
                        state.permission, device, !state.busy, actions,
                        state.shizukuAndroid17Warning, state.shizukuStopRisk, state.officialShizukuOnAndroid17,
                    )
                    GuideMethod.WIRELESS -> WirelessSteps(state.permission, device, !state.busy, actions)
                    GuideMethod.ROOT -> RootSteps(state.permission, !state.busy, actions)
                    GuideMethod.COMMAND -> AdbDirectSteps(state.permission, device, !state.busy, actions)
                }
            }
            // 旧版 Shizuku 在 Android 17 上已就绪也会中途停止，这时不再招呼回首页开始，先换装。
            if (ready && !state.shizukuStopRisk) {
                PanelCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr(R.string.guide_ready_title), style = MaterialTheme.typography.titleMedium)
                            BodyText(tr(R.string.guide_ready_detail), Modifier.padding(top = 4.dp))
                        }
                        MascotImage(R.drawable.chibi_ok, themeArt(R.drawable.chibi_ok), null, Modifier.padding(start = 8.dp).width(112.dp))
                    }
                    Button({ navigator.openTab(Tab.HOME) }, Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(tr(R.string.guide_back_home))
                    }
                }
            }

            if (shown == GuideMethod.SHIZUKU) ZakoUsageCard()
            if (shown == GuideMethod.WIRELESS) WirelessTutorialCard()

            SectionLabel(tr(R.string.guide_what_happens))
            PanelCard {
                TipRow(M7Icons.Display, tr(R.string.guide_happens_virtual))
                TipRow(M7Icons.Phone, tr(R.string.guide_happens_flash))
                TipRow(M7Icons.Game, tr(R.string.guide_happens_login))
                TipRow(M7Icons.Info, tr(R.string.guide_happens_account))
            }

            SectionLabel(tr(R.string.guide_stability))
            PanelCard {
                if (device.oplus) {
                    TipRow(M7Icons.Warning, tr(R.string.guide_tip_oplus), tone = Tone.WARNING)
                    TipRow(M7Icons.Display, tr(R.string.guide_tip_oplus_display), tone = Tone.WARNING)
                    TipRow(M7Icons.Warning, tr(R.string.guide_tip_miui), tone = Tone.NEUTRAL)
                } else {
                    TipRow(
                        M7Icons.Warning, tr(R.string.guide_tip_miui),
                        tone = if (device.miui) Tone.WARNING else Tone.NEUTRAL,
                    )
                    TipRow(M7Icons.Warning, tr(R.string.guide_tip_oplus), tone = Tone.NEUTRAL)
                    TipRow(M7Icons.Display, tr(R.string.guide_tip_oplus_display), tone = Tone.NEUTRAL)
                }
                TipRow(M7Icons.ScreenOff, tr(R.string.guide_tip_lock))
                TipRow(M7Icons.Stop, tr(R.string.guide_tip_clean))
                TipRow(M7Icons.Battery, tr(R.string.guide_tip_battery))
                if (device.sdk >= 33) {
                    TipRow(M7Icons.Notifications, tr(R.string.guide_tip_notification))
                }
                OutlinedButton(actions.openAppSettings, Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(tr(R.string.open_app_settings))
                }
            }
        }
    }
}

/** 按本机检测结果排：有 Shizuku 它第一，有 Root 它第一，都没有无线调试第一；命令永远垫底。 */
private fun orderedMethods(state: TaskState, device: DeviceInfo): List<GuideMethod> {
    val order = when {
        state.shizukuDetected -> listOf(
            GuideMethod.SHIZUKU, GuideMethod.WIRELESS, GuideMethod.ROOT, GuideMethod.COMMAND
        )
        state.rootDetected -> listOf(
            GuideMethod.ROOT, GuideMethod.WIRELESS, GuideMethod.SHIZUKU, GuideMethod.COMMAND
        )
        else -> listOf(
            GuideMethod.WIRELESS, GuideMethod.SHIZUKU, GuideMethod.ROOT, GuideMethod.COMMAND
        )
    }
    return if (device.wirelessDebuggingSupported) order
    else order.filter { it != GuideMethod.WIRELESS }
}

private val GuideMethod.label: Int
    get() = when (this) {
        GuideMethod.SHIZUKU -> R.string.method_shizuku
        GuideMethod.WIRELESS -> R.string.method_wireless
        GuideMethod.ROOT -> R.string.method_root
        GuideMethod.COMMAND -> R.string.method_command
    }

/** 在线安装入口：先检查更新，有新版才下载；同版本直接复用上次的安装包。 */
@Composable
private fun ZakoStatusCard(actions: AppActions, enabled: Boolean) {
    val zako by actions.zakoState.collectAsStateWithLifecycle()
    StepButton(tr(R.string.shizuku_download_check), actions.downloadShizuku, enabled = enabled)
    when (zako.phase) {
        ZakoPhase.IDLE -> BodyText(tr(R.string.zako_idle), Modifier.padding(top = 4.dp))
        ZakoPhase.CHECKING -> Notice(tr(R.string.zako_checking, zako.version ?: "…"), tone = Tone.ACTIVE)
        ZakoPhase.DOWNLOADING -> Notice(
            if (zako.percent >= 0) tr(R.string.zako_downloading_percent, zako.percent) else tr(R.string.zako_downloading),
            Modifier.padding(top = 8.dp), tone = Tone.ACTIVE,
        )
        ZakoPhase.READY -> {
            Notice(tr(R.string.zako_ready, zako.version ?: ""), Modifier.padding(top = 8.dp), tone = Tone.SUCCESS)
            OutlinedButton(actions.installZako, Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                Text(tr(R.string.zako_install_ready))
            }
        }
        ZakoPhase.FAILED -> Notice(zako.message ?: tr(R.string.zako_failed), Modifier.padding(top = 8.dp), tone = Tone.ERROR)
    }
    zako.message?.takeIf { zako.phase == ZakoPhase.CHECKING }?.let {
        BodyText(it, Modifier.padding(top = 4.dp))
    }
}

/** 在线安装现在拉的是原版 Shizuku：展开说明怎么激活、怎么给小助手授权。 */
@Composable
private fun ZakoUsageCard() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    PanelCard {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tr(R.string.shizuku_original_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(
                M7Icons.ArrowBack, tr(R.string.zako_usage_expand),
                Modifier.size(20.dp).rotate(if (expanded) 90f else 0f),
            )
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BodyText(tr(R.string.shizuku_original_body))
                BodyText(tr(R.string.shizuku_original_activate))
                BodyText(tr(R.string.shizuku_original_grant))
            }
        }
        if (!expanded) BodyText(tr(R.string.zako_usage_hint), Modifier.padding(top = 4.dp))
    }
}

/**
 * 小助手自带的「无线钥匙」：全程不用装第二个程序、不用电脑。
 * 这里给一份可展开的详细教程，免得用户对着四步说明猜。
 */
@Composable
private fun WirelessTutorialCard() {
    PanelCard {
        Text(tr(R.string.wireless_tutorial_title), style = MaterialTheme.typography.titleMedium)
        Expandable(tr(R.string.wireless_tutorial_expand)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BodyText(tr(R.string.wireless_tutorial_body))
                BodyText(tr(R.string.wireless_tutorial_notice))
                BodyText(tr(R.string.wireless_tutorial_reboot))
                BodyText(tr(R.string.wireless_tutorial_limit))
            }
        }
    }
}

/**
 * 小助手自己跑无线调试：常驻通知里直接输 6 位配对码（和 Shizuku 一样），
 * 用户不必离开系统「配对码」弹窗再返回应用——那样码会失效。
 */
@Composable
private fun WirelessSteps(permission: PermissionState, device: DeviceInfo, enabled: Boolean, actions: AppActions) {
    val context = LocalContext.current
    val pairing by WirelessPairing.state.collectAsStateWithLifecycle()
    var code by rememberSaveable { mutableStateOf("") }
    var showFallback by rememberSaveable { mutableStateOf(false) }
    val exportScope = rememberCoroutineScope()
    // 只认首页同源的 27333 探测结果。以前用 OR 把「配对状态机 READY」也当
    // 成已授权，于是里面显示已就绪、外面还是待授权，两个页面互相打架。
    val ready = permission == PermissionState.READY
    val mismatch = pairing.phase == WirelessPhase.READY && !ready

    val shell = remember(actions.adbDirectCommand) {
        WirelessPairing.shellFromCommand(actions.adbDirectCommand)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun notificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 24 &&
            !context.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    fun bringUpNotification() {
        runCatching {
            context.startForegroundService(WirelessPairingService.startIntent(context, shell))
        }.onFailure {
            runCatching { context.startService(WirelessPairingService.startIntent(context, shell)) }
        }
    }

    // 进入本页就发通知：它常驻在通知栏，去系统设置页时也会以 heads-up 弹出来。
    LaunchedEffect(shell) {
        if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed()) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        bringUpNotification()
    }
    // 只有真正离开引导页 / 切换授权方式才停服务；按 Home 去系统设置不会停。
    // READY 之后绝不能再发 STOP：WirelessPairing.stop() 会 closeStream()，
    // adbd 一关流设备端服务当场就没，27333 立刻不通（点授权就没反应）。
    DisposableEffect(Unit) {
        onDispose {
            if (WirelessPairing.state.value.phase != WirelessPhase.READY) {
                runCatching { context.startService(WirelessPairingService.stopIntent(context)) }
            } else {
                WirelessLog.log("guide.disposeKeepService", "phase=READY")
            }
        }
    }

    Notice(tr(R.string.wireless_self_contained_notice), tone = Tone.SUCCESS)
    if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed()) {
        Notice(tr(R.string.wireless_notify_need_permission), tone = Tone.WARNING)
        TextButton({ permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
            Text(tr(R.string.wireless_notify_open_permission))
        }
    }
    StepItem(1, tr(R.string.wireless_step_install_title), if (ready) StepState.DONE else StepState.CURRENT) {
        BodyText(tr(R.string.wireless_step_install_body, device.release), Modifier.padding(top = 4.dp))
        TextButton(actions.openDeveloperSettings, enabled = enabled) {
            Text(tr(R.string.adb_direct_open_developer))
        }
    }
    StepItem(2, tr(R.string.wireless_step_enable_title), if (pairing.pairingPort > 0) StepState.DONE else StepState.PENDING) {
        BodyText(tr(R.string.wireless_step_enable_body), Modifier.padding(top = 4.dp))
    }
    StepItem(3, tr(R.string.wireless_step_pair_title), if (ready) StepState.DONE else StepState.PENDING) {
        BodyText(tr(R.string.wireless_step_pair_body), Modifier.padding(top = 4.dp))
        Button({ bringUpNotification() }, Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp)) {
            Text(tr(R.string.wireless_notify_resend))
        }
        TextButton({ showFallback = !showFallback }, Modifier.padding(top = 6.dp)) {
            Text(tr(R.string.wireless_notify_fallback_title))
        }
        AnimatedVisibility(showFallback) {
            Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BodyText(tr(R.string.wireless_notify_fallback_body))
                OutlinedTextField(
                    value = code,
                    onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) code = it },
                    label = { Text(tr(R.string.wireless_code_label)) },
                    placeholder = { Text(tr(R.string.wireless_code_hint)) },
                    singleLine = true,
                    enabled = pairing.phase != WirelessPhase.PAIRING && pairing.phase != WirelessPhase.STARTING,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    {
                        if (pairing.phase == WirelessPhase.FAILED) WirelessPairing.retry()
                        else WirelessPairing.submitCode(code)
                    },
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    enabled = code.length == 6 && pairing.phase !in setOf(WirelessPhase.PAIRING, WirelessPhase.STARTING),
                ) {
                    Text(if (pairing.phase == WirelessPhase.FAILED) tr(R.string.wireless_pair_retry) else tr(R.string.wireless_pair_button))
                }
            }
        }
    }
    if (pairing.message.isNotBlank()) {
        // 状态机说 READY 但首页还没连上 27333 时，不再跟着报喜，明确告诉用户
        // 该做什么；否则绿卡「已就绪」配着首页「服务未运行」最容易被当成玄学。
        Notice(
            "${tr(R.string.wireless_status)}：${if (mismatch) "设备端服务还没连上：首页仍显示「待授权」。点下面「重新检测并授权」刷新；若反复失败，确认开发者选项 → 无线调试仍开着。" else pairing.message}",
            Modifier.padding(top = 8.dp),
            tone = when {
                mismatch -> Tone.WARNING
                pairing.phase == WirelessPhase.READY -> Tone.SUCCESS
                pairing.phase == WirelessPhase.FAILED -> Tone.ERROR
                else -> Tone.NEUTRAL
            },
        )
    }
    StepItem(4, tr(R.string.wireless_step_start_title), if (ready) StepState.DONE else StepState.PENDING, last = true) {
        BodyText(tr(R.string.wireless_step_start_body), Modifier.padding(top = 4.dp))
        StepButton(tr(R.string.wireless_recheck), actions.requestPermission, enabled = enabled)
    }
    Notice(tr(R.string.wireless_reboot_hint), Modifier.padding(top = 10.dp), tone = Tone.WARNING)
    OutlinedButton(
        {
            exportScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { WirelessLog.export(context) }
                }
                val text = result.fold(
                    onSuccess = { "无线调试日志已保存：$it" },
                    onFailure = { "导出失败：${it.message}" },
                )
                Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            }
        },
        Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Icon(M7Icons.Download, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("保存无线调试日志到 Download")
    }
    BodyText(
        "这份日志单独放在应用私有目录，不进反馈包、不上传；连不上时点上面保存到公共 Download，再把文件发给维护者即可。",
        Modifier.padding(horizontal = 4.dp),
    )
    if (device.sdk < 30) {
        Notice(tr(R.string.wireless_sdk_too_old), Modifier.padding(top = 8.dp), tone = Tone.ERROR)
    }
}

@Composable
private fun AdbDirectSteps(permission: PermissionState, device: DeviceInfo, enabled: Boolean, actions: AppActions) {
    val ready = permission == PermissionState.READY
    Notice(tr(R.string.adb_direct_limit_notice), tone = Tone.WARNING, icon = M7Icons.Warning)
    StepItem(1, tr(R.string.adb_direct_step_pc_title), if (ready) StepState.DONE else StepState.CURRENT) {
        BodyText(tr(R.string.adb_direct_step_pc_body))
        PanelCard {
            Text(
                actions.adbDirectCommand,
                Modifier.padding(4.dp).fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Button(actions.copyAdbDirectCommand, Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp)) {
            Text(tr(R.string.adb_direct_copy_command))
        }
        BodyText(tr(R.string.adb_direct_command_hint), Modifier.padding(top = 8.dp))
    }
    StepItem(2, tr(R.string.command_step_wireless_title), StepState.PENDING, last = true) {
        BodyText(tr(R.string.adb_direct_step_wireless_body, device.release))
        TextButton(actions.openDeveloperSettings, enabled = enabled) {
            Text(tr(R.string.adb_direct_open_developer))
        }
        BodyText(tr(R.string.adb_direct_wireless_pair_hint), Modifier.padding(top = 6.dp))
    }
    StepButton(tr(R.string.adb_direct_recheck), actions.requestPermission, enabled = enabled)
    if (ready) {
        Notice(tr(R.string.adb_direct_ready), Modifier.padding(top = 10.dp), tone = Tone.SUCCESS)
    } else {
        Notice(tr(R.string.adb_direct_not_ready), Modifier.padding(top = 10.dp), tone = Tone.WARNING)
    }
}

@Composable
private fun ShizukuSteps(
    permission: PermissionState,
    device: DeviceInfo,
    enabled: Boolean,
    actions: AppActions,
    android17Warning: Boolean,
    stopRisk: Boolean,
    officialOnAndroid17: Boolean,
) {
    val compat = bundledShizukuForSdk(device.sdk) == BundledShizuku.ANDROID17
    val position = when (permission) {
        PermissionState.NOT_INSTALLED -> 0
        PermissionState.NOT_RUNNING -> 1
        PermissionState.NOT_AUTHORIZED, PermissionState.NOT_CHECKED, PermissionState.CHECKING -> 2
        PermissionState.READY -> 3
    }
    fun stateOf(index: Int) = when {
        index < position -> StepState.DONE
        index == position -> StepState.CURRENT
        else -> StepState.PENDING
    }

    // 旧版在 Android 17 上已就绪也会中途停止，直接说要换装；其余官方旧版只是可能不兼容，连不上时再换。
    if (stopRisk) {
        Notice(tr(R.string.shizuku_android17_stop_warning), tone = Tone.WARNING)
    } else if (android17Warning) {
        Notice(tr(R.string.shizuku_android17_warning), tone = Tone.WARNING)
        BodyText(tr(R.string.shizuku_android17_migration), Modifier.padding(top = 8.dp))
    } else if (officialOnAndroid17) {
        // 官方版已就绪时能正常用，只是 Shizuku 里的授权列表显示为空，解释一句，不劝换装。
        Notice(tr(R.string.shizuku_android17_empty_list), Modifier.padding(bottom = 12.dp))
    }
    if (stopRisk || android17Warning) {
        TextButton(actions.openShizukuSettings, enabled = enabled) {
            Text(tr(R.string.shizuku_uninstall_original))
        }
    }
    StepItem(1, tr(R.string.guide_install_title), stateOf(0)) {
        if (position == 0) {
            BodyText(tr(if (compat) R.string.guide_install_compat_detail else R.string.guide_install_detail), Modifier.padding(top = 4.dp))
            ZakoStatusCard(actions, enabled)
            TextButton(actions.installShizuku, enabled = enabled) {
                Text(tr(R.string.install_shizuku_offline))
            }
        } else {
            BodyText(tr(R.string.guide_install_done))
        }
    }
    StepItem(2, tr(R.string.guide_start_title), stateOf(1)) {
        when {
            position < 1 -> BodyText(tr(R.string.guide_start_pending))
            position > 1 -> BodyText(tr(R.string.guide_start_done))
            else -> {
                val legacy = device.sdk <= 29
                Text(
                    tr(R.string.guide_this_device, device.release),
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                )
                BodyText(tr(if (legacy) R.string.guide_start_usb else R.string.guide_start_wireless), Modifier.padding(top = 4.dp))
                Notice(
                    tr(if (legacy) R.string.guide_start_usb_reboot else R.string.guide_start_wireless_reboot),
                    Modifier.padding(top = 10.dp), tone = Tone.WARNING,
                )
                StepButton(tr(R.string.open_shizuku), actions.openShizuku)
                Expandable(tr(if (legacy) R.string.guide_other_wireless else R.string.guide_other_usb)) {
                    BodyText(tr(if (legacy) R.string.guide_start_wireless else R.string.guide_start_usb))
                }
                TextButton(actions.openShizukuManual) {
                    Text(tr(R.string.shizuku_manual))
                    Spacer(Modifier.width(6.dp))
                    Icon(M7Icons.OpenInNew, null, Modifier.size(16.dp))
                }
            }
        }
    }
    StepItem(3, tr(R.string.guide_grant_title), stateOf(2), last = true) {
        when {
            position < 2 -> BodyText(tr(R.string.guide_grant_pending))
            position > 2 -> BodyText(tr(R.string.guide_grant_done))
            else -> {
                BodyText(tr(R.string.guide_grant_detail), Modifier.padding(top = 4.dp))
                StepButton(tr(R.string.authorize), actions.requestPermission, enabled = enabled)
                BodyText(tr(R.string.guide_grant_hint), Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun RootSteps(permission: PermissionState, enabled: Boolean, actions: AppActions) {
    val ready = permission == PermissionState.READY
    StepItem(1, tr(R.string.guide_root_check_title), if (ready) StepState.DONE else StepState.CURRENT, last = true) {
        if (ready) {
            BodyText(tr(R.string.guide_root_done))
        } else if (permission == PermissionState.CHECKING) {
            BodyText(tr(R.string.permission_checking_root))
        } else {
            val hint = rootPermissionHint(Privilege.ROOT, permission)
            if (hint != null) {
                BodyText(tr(hint), Modifier.padding(top = 4.dp))
            } else if (permission == PermissionState.NOT_INSTALLED) {
                Notice(tr(R.string.guide_root_missing), Modifier.padding(top = 10.dp), tone = Tone.ERROR, icon = M7Icons.Error)
            }
            StepButton(tr(R.string.check_root), actions.requestPermission, enabled = enabled)
        }
    }
    Notice(tr(R.string.guide_root_fallback), Modifier.padding(top = 14.dp), tone = Tone.WARNING, icon = M7Icons.Warning)
}

@Composable
private fun StepButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    Button(onClick, Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) {
        Text(text)
    }
}

@Composable
private fun Expandable(title: String, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(top = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Icon(M7Icons.ExpandMore, null, Modifier.rotate(if (open) 180f else 0f), tint = MaterialTheme.colorScheme.outline)
        }
        AnimatedVisibility(open) {
            Column {
                content()
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
