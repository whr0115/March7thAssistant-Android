package top.m7a.ui

import android.content.Intent
import android.content.res.Configuration
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.ui.platform.LocalContext
import top.m7a.PerformanceMode
import top.m7a.shouldWarnLowBattery
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import top.m7a.Catalog
import top.m7a.DisplayClue
import top.m7a.FeedbackFrame
import top.m7a.GamePreviewSource
import top.m7a.LogCategory
import top.m7a.LogEntry
import top.m7a.GuideMethod
import top.m7a.Privilege
import top.m7a.ZakoState
import top.m7a.R
import top.m7a.ReportEntry
import top.m7a.ReportState
import top.m7a.RunRecord
import top.m7a.TaskConfig
import top.m7a.TaskId
import top.m7a.TaskState
import top.m7a.UpdatePreferences
import top.m7a.detectedDisplayClues
import top.m7a.parseDisplayScaleDetails
import java.util.Locale

/** 界面发出的操作。任务相关的都转给契约里的 TaskController，其余是系统跳转和界面偏好。 */
internal class AppActions(
    val start: () -> Unit,
    val stop: () -> Unit,
    val selectTask: (TaskId) -> Unit,
    val updateConfig: (TaskConfig) -> Unit,
    val selectPrivilege: (Privilege) -> Unit,
    /** 引导页四档的选中；无线调试与 Shizuku 共用执行路径，但要分开显示和排序。 */
    val selectMethod: (GuideMethod) -> Unit,
    val requestPermission: () -> Unit,
    val openShizuku: () -> Unit,
    val installShizuku: () -> Unit,
    val downloadShizuku: () -> Unit,
    val openShizukuManual: () -> Unit,
    val openProjectPage: () -> Unit,
    val openUpdateUrl: (String) -> Unit,
    val openAppSettings: () -> Unit,
    val openNotificationSettings: () -> Unit,
    val openDisplaySettings: () -> Unit,
    val openBatterySaverSettings: () -> Unit,
    val openOplusGameAssistant: () -> Unit,
    val openDeveloperSettings: () -> Unit,
    val openLocaleSettings: () -> Unit,
    /** 关闭荣耀「智能分辨率」提示弹窗；参数为 true 表示用户明确确认已关闭，以后不再弹出。 */
    val dismissHonorSmartResolutionPrompt: (Boolean) -> Unit,
    /** 关闭 OPPO / 一加 / 真我「禁止权限监控」提示弹窗；参数为 true 表示用户明确确认已开启，以后不再弹出。 */
    val dismissOplusPermissionMonitoringPrompt: (Boolean) -> Unit,
    /** 关闭本次「画面缩放或模糊」排查指引弹窗。 */
    val dismissDisplayScalePrompt: () -> Unit,
    /** 打包反馈文件后交给系统分享或保存，参数表示是否附带出错画面。 */
    val saveFeedback: (Boolean) -> Unit,
    val shareFeedback: (Boolean) -> Unit,
    /** 复制成可直接粘贴的纯文本反馈 / 保存单个 .txt；参数：是否附画面、补充说明。 */
    val copyFeedbackText: (Boolean, String) -> Unit,
    val saveFeedbackText: (Boolean, String) -> Unit,
    /** 上报到本二改维护者邮箱：生成脱敏文本后交给系统邮件 App 发送。 */
    val sendFeedbackEmail: (Boolean, String) -> Unit,
    /** 上游原项目通道，界面不再暴露，仅保留兼容。 */
    val uploadReport: (Boolean, String) -> Unit,
    val copyReportCode: (String) -> Unit,
    val dismissReport: () -> Unit,
    val setTelemetryEnabled: (Boolean) -> Unit,
    val openShizukuSettings: () -> Unit,
    /** ADB 直连引导页展示的可复制命令，以及「复制」按钮。 */
    val adbDirectCommand: String,
    val copyAdbDirectCommand: () -> Unit,
    /** 下载授权服务：检查更新后的状态、开始检查下载、安装已下载包。 */
    val zakoState: StateFlow<ZakoState>,
    val installZako: () -> Unit,
    /** 打开页面时读一次网络状态；仅 Wi-Fi 下载用它拦一次。 */
    val onWifi: () -> Boolean = { true },
    /** 导出 / 导入设置备份 json。 */
    val exportSettings: () -> Unit = {},
    val importSettings: () -> Unit = {},
)

/** 不来自任务契约的界面状态。 */
internal class DeviceInfo(
    val sdk: Int,
    val release: String,
    val miui: Boolean,
    val honor: Boolean = false,
    val oplus: Boolean = false,
    val vivo: Boolean = false,
    val notificationsAllowed: Boolean,
    val version: String,
    val ignoringBatteryOptimizations: Boolean? = null,
    val powerSaveMode: Boolean? = null,
    val colorCorrectionActive: Boolean? = null,
    val hasOplusGameAssistant: Boolean = false,
    /** Android 11+ 且带 Wi-Fi 硬件才支持本机无线调试；不支持时引导页不显示该档。 */
    val wirelessDebuggingSupported: Boolean = true,
)

internal enum class Tab(val label: Int, val icon: ImageVector) {
    HOME(R.string.tab_home, M7Icons.Home),
    TASKS(R.string.tab_tasks, M7Icons.Tasks),
    WISH(R.string.tab_wish, M7Icons.Gift),
    RECORD(R.string.tab_record, M7Icons.Shield),
    LOGS(R.string.tab_logs, M7Icons.Logs),
    SETTINGS(R.string.tab_settings, M7Icons.Settings),
}

internal enum class SubPage { GUIDE, STATUS, POWER_PLAN, TEAM_RULES, UPDATE, FEEDBACK, PREFLIGHT, ABOUT, TIMELINE, MIYOUSHE, MIYOUSHE_CHECKIN, WEB_GAME_CHOICE, WEB_LOGIN, WEB_TASKS, WEB_SETTINGS }

/** 调试构建用模拟数据预览界面时的输入，见 debug 源集的 demoFrom。 */
internal class Demo(
    val state: TaskState,
    val logs: List<LogEntry>,
    val tab: Tab,
    val page: SubPage?,
    val theme: ThemeMode?,
    val installedVersion: String?,
    val sdk: Int? = null,
    val release: String? = null,
    val honor: Boolean? = null,
    val oplus: Boolean? = null,
    val miui: Boolean? = null,
    val vivo: Boolean? = null,
    val powerSaveMode: Boolean? = null,
    val record: RunRecord? = null,
    val report: ReportState? = null,
    val reportHistory: List<ReportEntry> = emptyList(),
)

internal class Navigator(val openTab: (Tab) -> Unit, val open: (SubPage) -> Unit, val back: () -> Unit)

@Composable
internal fun App(
    state: TaskState,
    logs: List<LogEntry>,
    catalog: () -> Catalog,
    device: DeviceInfo,
    appearance: Appearance,
    actions: AppActions,
    updatePreferences: UpdatePreferences,
    initialTab: Tab = Tab.HOME,
    initialPage: SubPage? = null,
    updater: AppUpdater,
    gamePreview: GamePreviewSource? = null,
    telemetryEnabled: Boolean,
    lastRun: RunRecord? = null,
    feedbackFrames: () -> List<FeedbackFrame> = { emptyList() },
    packingFeedback: Boolean = false,
    report: ReportState = ReportState.Idle,
    reportHistory: List<ReportEntry> = emptyList(),
) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var page by rememberSaveable { mutableStateOf(initialPage) }
    var focusTheme by rememberSaveable { mutableStateOf(false) }
    // 低电量守卫：只在打开页面时读一次电量，不注册常驻广播；只提示，不擅自切档。
    val context = LocalContext.current
    var lowBattery by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val percent = if (scale > 0 && level >= 0) level * 100 / scale else -1
        lowBattery = shouldWarnLowBattery(state.config.performanceMode, percent, plugged != 0)
    }
    val hint = appearance.hint
    LaunchedEffect(hint) {
        if (hint != null) {
            delay((hint.until - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            appearance.dismissHint(hint)
        }
    }
    val update by updater.snapshot.collectAsStateWithLifecycle()
    // 自动检查到新版本时弹一次「有更新，要不要更新」。点过「取消」的版本记进偏好，
    // 同一版本不再反复弹；出现更新的版本、或任务结束后回到主页面再弹。
    // 在更新页手动检查 / 切频道时 page != null，不会被弹窗盖住。
    var updatePromptVersion by rememberSaveable { mutableStateOf<String?>(null) }
    /** 「发现新版本」弹窗点确定后先弹测速窗，由用户自己挑下载线路。 */
    var updateProbeRequested by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(update.state, page, state.busy) {
        val version = shouldPromptUpdate(
            update.state, page == null, state.busy, updatePreferences.promptDismissedVersion,
        )
        if (version != null && updatePromptVersion == null) updatePromptVersion = version
    }
    // 每个页面的折叠状态和滚动位置单独保存，进出子页面后保持原样。
    val pages = rememberSaveableStateHolder()
    val latestTaskLog = logs.lastOrNull { it.category == LogCategory.TASK }?.message
    val navigator = Navigator(
        openTab = {
            page = null
            tab = it
        },
        open = {
            page = it
            if (it == SubPage.UPDATE && update.state == UpdateState.Idle && update.detectedVersion != null) updater.check()
        },
        back = { page = null },
    )
    BackHandler(page != null) { page = null }
    BackHandler(page == null && tab != Tab.HOME) { tab = Tab.HOME }

    // 平板 / 折叠屏展开：内容居中限宽；大屏横屏改用左侧导航栏。
    val layout = rememberAppLayout()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (page == null && !layout.useRail) {
                // 大屏上底部栏也跟着内容居中限宽，不然几个图标会被拉到屏幕两端。
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    NavigationBar(
                        modifier = Modifier.fillMaxWidth().adaptiveWidth(layout.maxWidthDp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        for (item in Tab.entries) {
                            NavigationBarItem(
                                selected = tab == item,
                                onClick = { tab = item },
                                icon = { Icon(item.icon, null) },
                                label = { Text(tr(item.label)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = if (LocalEvernight.current) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding)) {
            if (layout.useRail && page == null) {
                NavigationRail(
                    modifier = Modifier.fillMaxHeight(),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Spacer(Modifier.size(12.dp))
                    for (item in Tab.entries) {
                        NavigationRailItem(
                            selected = tab == item,
                            onClick = { tab = item },
                            icon = { Icon(item.icon, null) },
                            label = { Text(tr(item.label)) },
                        )
                    }
                }
            }
            AnimatedContent(
                targetState = page to tab,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "screen",
            ) { (currentPage, currentTab) ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .then(if (currentPage == SubPage.MIYOUSHE || currentPage == SubPage.MIYOUSHE_CHECKIN
                                  || currentTab == Tab.WISH) Modifier
                                  else Modifier.adaptiveWidth(layout.maxWidthDp))
                            .fillMaxWidth()
                    ) {
                pages.SaveableStateProvider(currentPage?.name ?: currentTab.name) {
                    when (currentPage) {
                        SubPage.GUIDE -> GuideScreen(state, device, actions, navigator)
                        SubPage.STATUS -> StatusScreen(state, latestTaskLog, navigator)
                        SubPage.POWER_PLAN -> PowerPlanScreen(state, catalog, actions, navigator)
                        SubPage.TEAM_RULES -> TeamRulesScreen(state, catalog, actions, navigator)
                        SubPage.UPDATE -> UpdateScreen(
                            device.version, state.busy, update, updater, updatePreferences,
                            actions.openUpdateUrl, navigator.back,
                            onWifi = actions.onWifi,
                            wifiOnlyDownload = state.config.wifiOnlyDownload,
                        )
                        SubPage.FEEDBACK -> FeedbackScreen(
                            state, lastRun, logs.isNotEmpty(), feedbackFrames, packingFeedback, report, reportHistory,
                            actions, navigator,
                        )
                        SubPage.PREFLIGHT -> PreflightScreen(state, device, actions, navigator)
                        SubPage.ABOUT -> AboutScreen(actions, navigator)
                        SubPage.TIMELINE -> RunTimelineScreen(lastRun, navigator)
                        SubPage.MIYOUSHE -> MiyousheScreen(navigator, state.busy)
                        // 任务页的「米游社签到」只开签到：祈愿簿与战绩各有自己的底部导航 Tab。
                        SubPage.MIYOUSHE_CHECKIN -> MiyousheScreen(navigator, state.busy, checkinOnly = true)
                        SubPage.WEB_GAME_CHOICE -> WebCloudGameChoiceScreen(navigator)
                        SubPage.WEB_LOGIN -> WebCloudLoginScreen(navigator)
                        SubPage.WEB_TASKS -> WebCloudTasksScreen(navigator)
                        SubPage.WEB_SETTINGS -> WebCloudSettingsScreen(navigator, actions)
                        null -> when (currentTab) {
                            Tab.HOME -> HomeScreen(
                                state, latestTaskLog, actions, navigator, appearance,
                                openTheme = {
                                    appearance.useShortcut()
                                    focusTheme = true
                                    navigator.openTab(Tab.SETTINGS)
                                },
                                updateVersion = update.detectedVersion,
                                gamePreview = gamePreview.takeIf {
                                    page == null && tab == Tab.HOME &&
                                        state.config.performanceMode != PerformanceMode.POWER_SAVER
                                },
                                // 省电档不给常驻取帧，只留「临时看一眼」的单帧入口。
                                singleFrameSource = gamePreview.takeIf {
                                    page == null && tab == Tab.HOME &&
                                        state.config.performanceMode == PerformanceMode.POWER_SAVER
                                },
                                device = device,
                            )
                            Tab.TASKS -> TasksScreen(state, catalog, actions, navigator)
                            Tab.WISH -> WishScreen()
                            Tab.RECORD -> RecordScreen()
                            Tab.LOGS -> LogsScreen(state, logs, lastRun, device, navigator)
                            Tab.SETTINGS -> SettingsScreen(
                                state, device, appearance, actions, navigator, telemetryEnabled, focusTheme,
                                onThemeFocused = { focusTheme = false },
                            )
                        }
                        }
                    }
                    }
                }
            }
        }
    }
    updatePromptVersion?.let { version ->
        UpdateAvailableDialog(
            version = version,
            installedVersion = device.version,
            onConfirm = {
                updatePreferences.promptDismissedVersion = version
                updatePromptVersion = null
                // 「确定」＝同意更新：先弹测速窗，用户自己选线路后才开始下载。
                updateProbeRequested = true
            },
            onCancel = {
                updatePreferences.promptDismissedVersion = version
                updatePromptVersion = null
            },
        )
    }
    if (updateProbeRequested) {
        val probeAvailable = update.state as? UpdateState.Available
        UpdateSourceProbeDialog(
            onSelect = { selected ->
                updateProbeRequested = false
                updatePreferences.source = selected
                if (probeAvailable != null && !probeAvailable.packageState.busy &&
                    (!state.config.wifiOnlyDownload || actions.onWifi())
                ) {
                    updater.download(selected)
                }
                navigator.open(SubPage.UPDATE)
            },
            onDismiss = {
                updateProbeRequested = false
                navigator.open(SubPage.UPDATE)
            },
        )
    }
    if (lowBattery) {
        AlertDialog(
            onDismissRequest = { lowBattery = false },
            title = { Text(tr(R.string.battery_guard_title)) },
            text = { Text(tr(R.string.battery_guard_body)) },
            confirmButton = {
                TextButton(onClick = { lowBattery = false }) { Text(tr(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    lowBattery = false
                    page = null
                    tab = Tab.SETTINGS
                }) { Text(tr(R.string.battery_guard_go_settings)) }
            },
        )
    }
    if (device.honor && state.honorSmartResolutionPrompt) {
        HonorSmartResolutionDialog(
            onOpenDisplaySettings = actions.openDisplaySettings,
            onDismissTemporarily = { actions.dismissHonorSmartResolutionPrompt(false) },
            onConfirmClosed = { actions.dismissHonorSmartResolutionPrompt(true) },
        )
    } else if (state.displayScalePrompt) {
        val clues = detectedDisplayClues(
            parseDisplayScaleDetails(state.displayScaleDetails),
            powerSaveMode = device.powerSaveMode,
            colorCorrectionActive = device.colorCorrectionActive,
        )
        DisplayScaleAbnormalDialog(
            oplus = device.oplus,
            hasOplusGameAssistant = device.hasOplusGameAssistant,
            clues = clues,
            onOpenOplusGameAssistant = actions.openOplusGameAssistant,
            onOpenDisplaySettings = actions.openDisplaySettings,
            onOpenBatterySaverSettings = actions.openBatterySaverSettings,
            onDismiss = actions.dismissDisplayScalePrompt,
        )
    } else if (device.oplus && state.oplusPermissionMonitoringPrompt) {
        OplusPermissionMonitoringDialog(
            onOpenDeveloperSettings = actions.openDeveloperSettings,
            onOpenLocaleSettings = actions.openLocaleSettings,
            onOpenShizukuManual = actions.openShizukuManual,
            onDismissTemporarily = { actions.dismissOplusPermissionMonitoringPrompt(false) },
            onConfirmEnabled = { actions.dismissOplusPermissionMonitoringPrompt(true) },
        )
    }
}

/**
 * 检测到游戏已到达标题界面但画面存在缩放或模糊时的排查指引弹窗。
 * 仅作只读检测与手动设置指引，不代替用户修改任何系统或游戏助手开关。
 */
@Composable
private fun DisplayScaleAbnormalDialog(
    oplus: Boolean,
    hasOplusGameAssistant: Boolean,
    clues: List<DisplayClue>,
    onOpenOplusGameAssistant: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
    onOpenBatterySaverSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val showBatterySaver = clues.any { it is DisplayClue.PowerSaveMode }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(M7Icons.Warning, null, tint = LocalBrand.current.warning) },
        title = { Text(tr(R.string.display_scale_dialog_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(tr(R.string.display_scale_dialog_intro), style = MaterialTheme.typography.bodyMedium)
                if (clues.isNotEmpty()) {
                    val clueLines = buildList {
                        for (clue in clues) {
                            add(
                                when (clue) {
                                    DisplayClue.PowerSaveMode -> tr(R.string.display_clue_power_save)
                                    is DisplayClue.DownscaleFactor -> tr(
                                        R.string.display_clue_downscale,
                                        String.format(Locale.ROOT, "%.2f", clue.factor),
                                    )
                                    is DisplayClue.BufferSize -> tr(R.string.display_clue_buffer_size, clue.size)
                                    DisplayClue.EyeProtect -> tr(R.string.display_clue_eye_protect)
                                    DisplayClue.LowResolutionSwitch -> tr(R.string.display_clue_low_resolution)
                                    DisplayClue.ColorCorrection -> tr(R.string.display_clue_color_correction)
                                }
                            )
                        }
                    }.joinToString("\n")
                    Notice(
                        "${tr(R.string.display_scale_dialog_clues_heading)}\n$clueLines",
                        tone = Tone.WARNING,
                        icon = M7Icons.Warning,
                    )
                }
                Text(
                    tr(if (oplus) R.string.display_scale_dialog_body_oplus else R.string.display_scale_dialog_body_generic),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (oplus && hasOplusGameAssistant) {
                    OutlinedButton(
                        onOpenOplusGameAssistant,
                        Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) {
                        Text(tr(R.string.display_scale_open_game_assistant))
                        Spacer(Modifier.width(6.dp))
                        Icon(M7Icons.OpenInNew, null, Modifier.size(16.dp))
                    }
                }
                OutlinedButton(
                    onOpenDisplaySettings,
                    Modifier.fillMaxWidth().heightIn(min = 44.dp),
                ) {
                    Text(tr(R.string.honor_smart_resolution_open_settings))
                    Spacer(Modifier.width(6.dp))
                    Icon(M7Icons.OpenInNew, null, Modifier.size(16.dp))
                }
                if (showBatterySaver) {
                    OutlinedButton(
                        onOpenBatterySaverSettings,
                        Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) {
                        Text(tr(R.string.display_scale_open_battery_saver))
                        Spacer(Modifier.width(6.dp))
                        Icon(M7Icons.OpenInNew, null, Modifier.size(16.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(tr(R.string.display_scale_dialog_ok))
            }
        },
    )
}

/**
 * 荣耀设备出错时的「智能分辨率」强确认弹窗。
 * 禁止误点外部或返回键跳过；只有勾选确认已关闭后才允许点「已关闭，不再提示」写入持久状态。
 */
@Composable
private fun HonorSmartResolutionDialog(
    onOpenDisplaySettings: () -> Unit,
    onDismissTemporarily: () -> Unit,
    onConfirmClosed: () -> Unit,
) {
    var confirmed by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        icon = { Icon(M7Icons.Warning, null, tint = LocalBrand.current.warning) },
        title = { Text(tr(R.string.honor_smart_resolution_dialog_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(tr(R.string.honor_smart_resolution_dialog_body), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(
                    onOpenDisplaySettings,
                    Modifier.fillMaxWidth().heightIn(min = 44.dp),
                ) {
                    Text(tr(R.string.honor_smart_resolution_open_settings))
                    Spacer(Modifier.width(6.dp))
                    Icon(M7Icons.OpenInNew, null, Modifier.size(16.dp))
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .toggleable(value = confirmed, role = Role.Checkbox) { confirmed = it }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = confirmed, onCheckedChange = null)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        tr(R.string.honor_smart_resolution_confirm_checkbox),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirmClosed, enabled = confirmed) {
                Text(tr(R.string.honor_smart_resolution_confirm_button))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissTemporarily) {
                Text(tr(R.string.honor_smart_resolution_later_button))
            }
        },
    )
}

/**
 * OPPO / 一加 / 真我设备在 Shizuku 模式下点按/启动异常时的「禁止权限监控」强确认弹窗。
 * 常规步骤默认展示，ColorOS 16.0.7+ 切英文步骤折叠在下方按需展开；只有勾选确认后才持久化不再弹出。
 */
@Composable
private fun OplusPermissionMonitoringDialog(
    onOpenDeveloperSettings: () -> Unit,
    onOpenLocaleSettings: () -> Unit,
    onOpenShizukuManual: () -> Unit,
    onDismissTemporarily: () -> Unit,
    onConfirmEnabled: () -> Unit,
) {
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var showColorOs16Steps by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        icon = { Icon(M7Icons.Warning, null, tint = LocalBrand.current.warning) },
        title = { Text(tr(R.string.oplus_permission_monitoring_dialog_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(tr(R.string.oplus_permission_monitoring_dialog_body), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(
                    onOpenDeveloperSettings,
                    Modifier.fillMaxWidth().heightIn(min = 44.dp),
                ) {
                    Text(tr(R.string.oplus_permission_monitoring_open_dev_settings))
                    Spacer(Modifier.width(6.dp))
                    Icon(M7Icons.OpenInNew, null, Modifier.size(16.dp))
                }
                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable(role = Role.Button) { showColorOs16Steps = !showColorOs16Steps }
                            .heightIn(min = 44.dp)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            tr(R.string.oplus_permission_monitoring_coloros16_toggle),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Icon(
                            M7Icons.ExpandMore, null,
                            Modifier.rotate(if (showColorOs16Steps) 180f else 0f),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    AnimatedVisibility(showColorOs16Steps) {
                        Column(
                            Modifier.padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                tr(R.string.oplus_permission_monitoring_coloros16_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onOpenLocaleSettings,
                                Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            ) {
                                Text(tr(R.string.oplus_permission_monitoring_open_locale_settings))
                                Spacer(Modifier.width(6.dp))
                                Icon(M7Icons.OpenInNew, null, Modifier.size(16.dp))
                            }
                            TextButton(
                                onOpenShizukuManual,
                                Modifier.align(Alignment.End),
                            ) {
                                Text(tr(R.string.shizuku_manual))
                                Spacer(Modifier.width(6.dp))
                                Icon(M7Icons.OpenInNew, null, Modifier.size(16.dp))
                            }
                        }
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .toggleable(value = confirmed, role = Role.Checkbox) { confirmed = it }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = confirmed, onCheckedChange = null)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        tr(R.string.oplus_permission_monitoring_confirm_checkbox),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirmEnabled, enabled = confirmed) {
                Text(tr(R.string.oplus_permission_monitoring_confirm_button))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissTemporarily) {
                Text(tr(R.string.oplus_permission_monitoring_later_button))
            }
        },
    )
}
