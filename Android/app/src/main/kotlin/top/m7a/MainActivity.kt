package top.m7a

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.core.content.FileProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import top.m7a.ui.App
import top.m7a.ui.AndroidAppUpdater
import top.m7a.ui.AppActions
import top.m7a.ui.Appearance
import top.m7a.ui.EvernightIntro
import top.m7a.ui.DeviceInfo
import top.m7a.ui.GitHubUpdateReleases
import top.m7a.ui.M7ATheme
import top.m7a.ui.PaidQueueDialog
import top.m7a.ui.ThemeMode
import top.m7a.ui.UnofficialDisclaimerDialog
import top.m7a.ui.NewCodesDialog
import top.m7a.ui.UpdateCheckController
import top.m7a.ui.UpdateApkStore
import top.m7a.ui.apkInstallIntent
import top.m7a.ui.demoFrom
import top.m7a.ui.rememberDemoUpdater
import top.m7a.ui.reportServerFrom
import top.m7a.ui.unknownApkSourcesIntent

/** 桌面长按图标快捷方式带过来的任务 id。 */
internal const val SHORTCUT_TASK_EXTRA = "m7a_shortcut_task"

/** 正式界面的宿主。任务状态和操作都走 TaskController，这里只处理系统权限、文件选择和外部跳转。 */
internal fun shouldKeepScreenOn(state: TaskState, demoMode: Boolean): Boolean =
    !demoMode && state.busy && !state.panelOff

class MainActivity : ComponentActivity() {
    private val controller by lazy { TaskController.get(this) }
    private lateinit var appearance: Appearance
    private val updatePreferences by lazy { UpdatePreferences(applicationContext) }
    private val usage by lazy { UsageTelemetry.get(this) }
    private val reporter by lazy { IssueReporter.get(this) }
    private val zako by lazy { ZakoShizukuUpdater(this, lifecycleScope) }
    private var demoMode = false
    private var demoHonorPrompt by mutableStateOf(false)
    private var demoOplusPrompt by mutableStateOf(false)
    private var demoDisplayScalePrompt by mutableStateOf(false)
    private var notificationsAllowed by mutableStateOf(true)
    private var ignoringBatteryOptimizations by mutableStateOf<Boolean?>(null)
    private var powerSaveMode by mutableStateOf<Boolean?>(null)
    private var colorCorrectionActive by mutableStateOf<Boolean?>(null)
    private var hasOplusGameAssistant by mutableStateOf(false)
    private var telemetryEnabled by mutableStateOf(true)
    private var preparingShizukuInstall = false
    private var packingFeedback by mutableStateOf(false)
    private var feedbackWithFrames = true
    private var feedbackNote = ""

    private val notificationRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshNotifications()
        controller.start()
    }
    /** 设置备份：导出一个 json，换机或重装后一键导回。 */
    private val exportSettingsRequest =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { target ->
            if (target != null) {
                val ok = runCatching {
                    val json = settingsBackupJson(controller.state.value.config)
                    val stream = contentResolver.openOutputStream(target)
                    if (stream == null) {
                        false
                    } else {
                        stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        true
                    }
                }.getOrDefault(false)
                toast(if (ok) R.string.settings_backup_ok else R.string.settings_backup_failed)
            }
        }
    private val importSettingsRequest =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { target ->
            if (target != null) {
                val restored = runCatching {
                    val text = contentResolver.openInputStream(target)?.use { it.readBytes().toString(Charsets.UTF_8) }
                    parseSettingsBackup(text)
                }.getOrNull()
                if (restored != null) {
                    controller.updateConfig(restored)
                    toast(R.string.settings_restore_ok)
                } else {
                    toast(R.string.settings_restore_failed)
                }
            }
        }
    private val feedbackRequest = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { target ->
        if (target != null) saveFeedback(target)
    }
    private val textFeedbackRequest = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { target ->
        if (target != null) saveFeedback(target, asText = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        telemetryEnabled = usage.enabled
        val demo = demoFrom(intent)
        demoMode = demo != null
        demoHonorPrompt = demo?.state?.honorSmartResolutionPrompt == true
        demoOplusPrompt = demo?.state?.oplusPermissionMonitoringPrompt == true
        demoDisplayScalePrompt = demo?.state?.displayScalePrompt == true
        reportServerFrom(intent)?.let { reporter.server = it }
        appearance = ViewModelProvider(this)[AppearanceViewModel::class.java].load(demo != null, demo?.theme)
        val liveUpdater by lazy {
            val updates = ViewModelProvider(this)[AndroidUpdateViewModel::class.java]
            updates.updater
        }
        val actions = actions()
        val disclaimerDismissed = getSharedPreferences("task-options", MODE_PRIVATE)
            .getBoolean("disclaimer-dismissed", false)
        setContent {
            val dark = when (appearance.mode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK, ThemeMode.EVERNIGHT -> true
            }
            DisposableEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(bars, bars)
                onDispose {}
            }
            val state by controller.state.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) {
                if (!state.config.wifiOnlyUpdate || onWifi()) liveUpdater.check(automatic = true)
            }
            var disclaimerAccepted by rememberSaveable { mutableStateOf(demo != null || disclaimerDismissed) }
            LaunchedEffect(disclaimerAccepted) {
                if (disclaimerAccepted) controller.checkNewCodes()
            }
            val keepScreenOn = shouldKeepScreenOn(state, demo != null)
            DisposableEffect(keepScreenOn) {
                if (keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            val logs by controller.logs.collectAsStateWithLifecycle()
            val lastRun by controller.lastRun.collectAsStateWithLifecycle()
            val report by reporter.state.collectAsStateWithLifecycle()
            val reportHistory by reporter.history.collectAsStateWithLifecycle()
            val device = remember(
                notificationsAllowed, ignoringBatteryOptimizations, powerSaveMode, colorCorrectionActive, hasOplusGameAssistant,
            ) {
                DeviceInfo(
                    sdk = demo?.sdk ?: Build.VERSION.SDK_INT,
                    release = demo?.release ?: Build.VERSION.RELEASE,
                    miui = demo?.miui ?: isXiaomiDevice(),
                    honor = demo?.honor ?: isHonorDevice(),
                    oplus = demo?.oplus ?: isOplusDevice(),
                    vivo = demo?.vivo ?: isVivoDevice(),
                    notificationsAllowed = notificationsAllowed,
                    version = demo?.installedVersion ?: BuildConfig.VERSION_NAME,
                    ignoringBatteryOptimizations = if (demo != null) null else ignoringBatteryOptimizations,
                    powerSaveMode = if (demo != null) demo.powerSaveMode else powerSaveMode,
                    colorCorrectionActive = if (demo != null) null else colorCorrectionActive,
                    hasOplusGameAssistant = if (demo != null) demo.oplus == true else hasOplusGameAssistant,
                    wirelessDebuggingSupported = wirelessDebuggingSupported(),
                )
            }
            val evernight = appearance.evernightActive
            LaunchedEffect(evernight) {
                val name = tr(if (evernight) R.string.evernight_app_name else R.string.app_name)
                title = name
                val icon = if (evernight) R.drawable.evernight_logo else R.drawable.brand_logo
                @Suppress("DEPRECATION")
                setTaskDescription(ActivityManager.TaskDescription(name, BitmapFactory.decodeResource(resources, icon)))
            }
            M7ATheme(dark, appearance) {
                // 非官方二改免责提示：每次冷启动先确认，确认前不渲染主界面。
                // 演示/截图模式、或点过「不再提示」后跳过。
                if (!disclaimerAccepted) {
                    UnofficialDisclaimerDialog(
                        onAccept = { disclaimerAccepted = true },
                        onNever = {
                            getSharedPreferences("task-options", MODE_PRIVATE).edit()
                                .putBoolean("disclaimer-dismissed", true).apply()
                            disclaimerAccepted = true
                        },
                    )
                    return@M7ATheme
                }
                val newCodes by controller.newCodes.collectAsStateWithLifecycle()
                newCodes?.let { fresh ->
                    NewCodesDialog(
                        count = fresh.size,
                        onAccept = { controller.acceptNewCodes() },
                        onLater = { controller.dismissNewCodes() },
                    )
                }
                val paidMinutes by controller.paidQueue.collectAsStateWithLifecycle()
                paidMinutes?.let { minutes ->
                    if (state.config.paidQueuePrompt) {
                        PaidQueueDialog(
                            minutes = minutes,
                            onUsePaid = { controller.answerPaidQueue(true) },
                            onFree = { controller.answerPaidQueue(false) },
                        )
                    } else {
                        LaunchedEffect(minutes) { controller.answerPaidQueue(false) }
                    }
                }
                Box(Modifier.fillMaxSize()) {
                    if (demo != null) {
                        val preview = rememberDemoUpdater(intent, updatePreferences)
                        App(
                            demo.state.copy(
                                honorSmartResolutionPrompt = demoHonorPrompt,
                                oplusPermissionMonitoringPrompt = demoOplusPrompt,
                                displayScalePrompt = demoDisplayScalePrompt,
                            ),
                            demo.logs, controller::catalog, device, appearance, actions, updatePreferences,
                            initialTab = demo.tab, initialPage = demo.page, updater = preview, telemetryEnabled = telemetryEnabled,
                            lastRun = demo.record, feedbackFrames = controller::feedbackFrames, packingFeedback = packingFeedback,
                            report = demo.report ?: ReportState.Idle, reportHistory = demo.reportHistory,
                        )
                    } else {
                        val gamePreview by controller.preview.collectAsStateWithLifecycle()
                        App(
                            state, logs, controller::catalog, device, appearance, actions, updatePreferences,
                            updater = liveUpdater,
                            // 省电档也把 source 传下去，但只用于「临时看一眼」的单帧按钮，不建常驻连接。
                            gamePreview = gamePreview,
                            telemetryEnabled = telemetryEnabled,
                            lastRun = lastRun, feedbackFrames = controller::feedbackFrames, packingFeedback = packingFeedback,
                            report = report, reportHistory = reportHistory,
                        )
                    }
                    if (appearance.intro != null && state.config.performanceMode != PerformanceMode.POWER_SAVER) {
                        EvernightIntro(appearance)
                    }
                }
            }
        }
        // 桌面长按图标的「一键日常 / 一键兑换码」：选好任务，权限已就绪就直接开跑。
        intent.getStringExtra(SHORTCUT_TASK_EXTRA)?.let { name ->
            intent.removeExtra(SHORTCUT_TASK_EXTRA)
            TaskId.entries.firstOrNull { it.name == name }?.let { task ->
                controller.selectTask(task)
                if (!demoMode && controller.state.value.permission == PermissionState.READY) start()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        appearance.visible = true
        if (!demoMode) controller.appVisibilityChanged(true)
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            if (!demoMode) controller.appVisibilityChanged(false)
            appearance.visible = false
            appearance.finishIntro()
        }
        super.onStop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && appearance.intro != null) {
            if (event.action == KeyEvent.ACTION_UP) appearance.finishIntro()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        usage.appOpened()
        controller.refreshPermission()
        controller.recover()
        // 首页权限只看 27333；无线调试那条链路刚配对成功 / 刚被系统关掉时，
        // 这一次同步读往往早于服务起来。主动恢复并延迟补刷，避免首页永远
        // 停在「服务未运行」、引导页却报「已就绪」。
        if (!demoMode && controller.state.value.method == GuideMethod.WIRELESS &&
            controller.state.value.permission != PermissionState.READY) {
            WirelessPairing.recover()
            lifecycleScope.launch {
                delay(1_500)
                controller.refreshPermission()
                delay(3_000)
                controller.refreshPermission()
            }
        }
        refreshNotifications()
        refreshBatteryOptimization()
        refreshDisplayEnvironment()
    }

    private fun actions() = AppActions(
        start = ::start,
        stop = controller::stop,
        selectTask = { controller.selectTask(it) },
        updateConfig = { controller.updateConfig(it) },
        selectPrivilege = { controller.selectPrivilege(it) },
        selectMethod = { controller.selectMethod(it) },
        requestPermission = controller::requestPermission,
        openShizuku = {
            open(DeviceAccess.SHIZUKU_MANAGER_PACKAGES.firstNotNullOfOrNull {
                packageManager.getLaunchIntentForPackage(it)
            } ?: view(bundledShizukuForSdk(Build.VERSION.SDK_INT).releaseUrl))
        },
        installShizuku = ::installShizuku,
        downloadShizuku = { zako.checkAndDownload() },
        zakoState = zako.state,
        installZako = ::installZako,
        adbDirectCommand = controller.adbDirectCommand,
        copyAdbDirectCommand = { copyAdbDirectCommand(controller.adbDirectCommand) },
        openShizukuSettings = {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", SHIZUKU_MANAGER_PACKAGE, null)))
        },
        openShizukuManual = { open(view(tr(R.string.url_shizuku_manual))) },
        openProjectPage = { open(view(PROJECT_PAGE)) },
        openUpdateUrl = { open(view(it)) },
        openAppSettings = {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        },
        openNotificationSettings = {
            open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        },
        openDisplaySettings = ::openDisplaySettings,
        openBatterySaverSettings = ::openBatterySaverSettings,
        openOplusGameAssistant = ::openOplusGameAssistant,
        openDeveloperSettings = ::openDeveloperSettings,
        openLocaleSettings = ::openLocaleSettings,
        dismissHonorSmartResolutionPrompt = { confirmedClosed ->
            if (demoMode) demoHonorPrompt = false
            else controller.dismissHonorSmartResolutionPrompt(confirmedClosed)
        },
        dismissOplusPermissionMonitoringPrompt = { confirmedEnabled ->
            if (demoMode) demoOplusPrompt = false
            else controller.dismissOplusPermissionMonitoringPrompt(confirmedEnabled)
        },
        dismissDisplayScalePrompt = {
            if (demoMode) demoDisplayScalePrompt = false
            else controller.dismissDisplayScalePrompt()
        },
        saveFeedback = { withFrames ->
            feedbackWithFrames = withFrames
            runCatching { feedbackRequest.launch(feedbackFileName(System.currentTimeMillis())) }
                .onFailure { toast(R.string.no_app_to_open) }
        },
        shareFeedback = ::shareFeedback,
        copyFeedbackText = ::copyFeedbackText,
        saveFeedbackText = ::saveFeedbackText,
        sendFeedbackEmail = ::sendFeedbackEmail,
        uploadReport = ::uploadReport,
        copyReportCode = ::copyReportCode,
        dismissReport = { reporter.dismiss() },
        onWifi = ::onWifi,
        exportSettings = {
            runCatching { exportSettingsRequest.launch(settingsBackupFileName(System.currentTimeMillis())) }
                .onFailure { toast(R.string.settings_backup_failed) }
        },
        importSettings = {
            runCatching { importSettingsRequest.launch(arrayOf("application/json", "text/plain", "*/*")) }
                .onFailure { toast(R.string.settings_restore_failed) }
        },
        setTelemetryEnabled = {
            usage.setEnabled(it)
            telemetryEnabled = usage.enabled
        },
    )

    /**
     * Android 13+ 在点「开始任务」时先问一次通知权限；排队提示、进度和停止按钮都靠它。
     * Android 12 及以下没有运行时权限框，但用户可能在系统设置里手动关掉通知，
     * 这种情况下设置页的「通知」行会给出一键开启入口。无论是否允许都继续启动。
     */
    private fun start() {
        if (Build.VERSION.SDK_INT >= 33 && !askedForNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedForNotifications = true
            notificationRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            controller.start()
        }
    }

    /** 13+ 看运行时权限，24~32 看系统里 App 通知是否被关掉；旧版本无从判断就按允许。 */
    private fun refreshNotifications() {
        notificationsAllowed = when {
            Build.VERSION.SDK_INT >= 33 ->
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            Build.VERSION.SDK_INT >= 24 ->
                getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != false
            else -> true
        }
    }

    private fun refreshBatteryOptimization() {
        ignoringBatteryOptimizations = runCatching {
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        }.getOrNull()
    }

    private fun refreshDisplayEnvironment() {
        powerSaveMode = runCatching {
            getSystemService(PowerManager::class.java).isPowerSaveMode
        }.getOrNull()
        colorCorrectionActive = runCatching {
            Settings.Secure.getInt(contentResolver, "accessibility_display_inversion_enabled", 0) == 1 ||
                Settings.Secure.getInt(contentResolver, "accessibility_display_daltonizer_enabled", 0) == 1
        }.getOrNull()
        hasOplusGameAssistant = OPLUS_GAME_ASSISTANT_PACKAGES.any {
            runCatching { packageManager.getLaunchIntentForPackage(it) != null }.getOrDefault(false)
        }
    }

    private fun installShizuku() {
        if (controller.state.value.busy || preparingShizukuInstall) return
        if (shizukuPermission() != PermissionState.NOT_INSTALLED) {
            controller.refreshPermission()
            return
        }
        try {
            if (!packageManager.canRequestPackageInstalls()) {
                startActivity(unknownApkSourcesIntent(this))
                toast(R.string.update_install_permission)
                return
            }
        } catch (_: Exception) {
            toast(R.string.update_install_failed)
            return
        }
        preparingShizukuInstall = true
        lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) { prepareBundledShizuku(this@MainActivity) }
                if (shizukuPermission() != PermissionState.NOT_INSTALLED) {
                    controller.refreshPermission()
                } else if (!controller.state.value.busy) {
                    startActivity(apkInstallIntent(this@MainActivity, apk))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                toast(R.string.shizuku_install_failed)
            } finally {
                preparingShizukuInstall = false
            }
        }
    }

    private fun saveFeedback(target: Uri, asText: Boolean = false) {
        if (packingFeedback) return
        packingFeedback = true
        lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        checkNotNull(contentResolver.openOutputStream(target)).use { stream ->
                            if (asText) {
                                controller.writeFeedbackText(stream, feedbackWithFrames, feedbackNote)
                            } else {
                                controller.writeFeedback(stream, feedbackWithFrames)
                            }
                        }
                    }.isSuccess
                }
                toast(if (saved) {
                    if (asText) R.string.feedback_text_saved else R.string.feedback_saved
                } else R.string.feedback_failed)
            } finally {
                packingFeedback = false
            }
        }
    }

    /** 默认出口：整段反馈进剪贴板，直接粘贴给维护者 / AI 助手，不用解压、不用找文件。 */
    private fun copyFeedbackText(withFrames: Boolean, note: String) {
        if (packingFeedback) return
        packingFeedback = true
        lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        ByteArrayOutputStream().use { out ->
                            controller.writeFeedbackText(out, withFrames, note)
                            out.toString("UTF-8")
                        }
                    }.getOrNull()
                }
                val copied = text != null && runCatching {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(
                        ClipData.newPlainText(tr(R.string.feedback_text_label), text)
                    )
                }.isSuccess
                toast(if (copied) R.string.feedback_text_copied else R.string.feedback_failed)
            } finally {
                packingFeedback = false
            }
        }
    }

    /** 单个 .txt，比 zip 轻，能用任意文件/聊天 App 发出来。 */
    private fun saveFeedbackText(withFrames: Boolean, note: String) {
        feedbackWithFrames = withFrames
        feedbackNote = note
        runCatching { textFeedbackRequest.launch(feedbackTextFileName(System.currentTimeMillis())) }
            .onFailure { toast(R.string.no_app_to_open) }
    }

    /** 打包到缓存目录再交给系统分享面板。 */
    private fun shareFeedback(withFrames: Boolean) {
        if (packingFeedback) return
        packingFeedback = true
        lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    // 缓存里只留最新的一份。
                    val folder = File(cacheDir, FEEDBACK_FOLDER).apply {
                        deleteRecursively()
                        mkdirs()
                    }
                    File(folder, feedbackFileName(System.currentTimeMillis())).also { zip ->
                        zip.outputStream().use { controller.writeFeedback(it, withFrames) }
                    }
                }
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.feedback", file)
                val send = Intent(Intent.ACTION_SEND)
                    .setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(null, uri)
                startActivity(Intent.createChooser(send, tr(R.string.feedback_share_title)))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                toast(R.string.feedback_failed)
            } finally {
                packingFeedback = false
            }
        }
    }

    /** 安装刚下载好的 Zako 最新版；复用更新 APK 已开放的 shizuku-install/ 缓存目录。 */
    private fun installZako() {
        if (zako.state.value.apk == null) {
            toast(R.string.zako_no_apk)
            return
        }
        try {
            if (!packageManager.canRequestPackageInstalls()) {
                startActivity(unknownApkSourcesIntent(this))
                toast(R.string.update_install_permission)
                return
            }
        } catch (_: Exception) {
            toast(R.string.update_install_failed)
            return
        }
        if (!zako.install(this)) toast(R.string.zako_install_failed)
    }

    /**
     * 本二改的默认上报出口：把已脱敏的整段反馈交给系统邮件 App，收件人是维护者邮箱。
     * Android 不允许普通 App 静默代发邮件，所以最后一步由用户在邮件 App 里点发送；
     * 没有邮件 App 时提示改用「复制反馈文本」。
     */
    private fun sendFeedbackEmail(withFrames: Boolean, note: String) {
        if (packingFeedback) return
        packingFeedback = true
        lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        ByteArrayOutputStream().use { out ->
                            controller.writeFeedbackText(out, withFrames, note)
                            out.toString("UTF-8")
                        }
                    }.getOrNull()
                }
                if (text == null) {
                    toast(R.string.feedback_failed)
                    return@launch
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "message/rfc822"
                    putExtra(Intent.EXTRA_EMAIL, arrayOf(FEEDBACK_EMAIL))
                    putExtra(Intent.EXTRA_SUBJECT, tr(R.string.feedback_email_subject, BuildConfig.VERSION_NAME))
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                runCatching { startActivity(Intent.createChooser(send, tr(R.string.feedback_email_chooser))) }
                    .onFailure { toast(R.string.no_app_to_open) }
            } finally {
                packingFeedback = false
            }
        }
    }

    /** 上游原项目通道：界面已不再暴露，保留仅供兼容。 */
    private fun uploadReport(withFrames: Boolean, note: String) {
        val record = controller.lastRun.value ?: return
        if (demoMode || controller.state.value.busy) return
        reporter.send(record.id, record.task, withFrames, note, usage::identity) { directory, runId ->
            controller.prepareReport(directory, runId, withFrames, note)
        }
    }

    private fun copyAdbDirectCommand(command: String) {
        val copied = runCatching {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(
                ClipData.newPlainText(tr(R.string.adb_direct_command_label), command)
            )
            true
        }.getOrDefault(false)
        toast(if (copied) R.string.adb_direct_copied else R.string.feedback_failed)
    }

    private fun copyReportCode(code: String) {
        val copied = runCatching {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(tr(R.string.feedback_code_label), code))
        }.isSuccess
        // Android 13 起系统自己会提示已复制。
        if (copied && Build.VERSION.SDK_INT < 33) toast(R.string.feedback_code_copied)
    }

    private fun openDisplaySettings() {
        if (runCatching { startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS)) }.isSuccess) return
        open(Intent(Settings.ACTION_SETTINGS))
    }

    private fun openBatterySaverSettings() {
        if (runCatching { startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }.isSuccess) return
        open(Intent(Settings.ACTION_SETTINGS))
    }

    private fun openOplusGameAssistant() {
        val launch = OPLUS_GAME_ASSISTANT_PACKAGES.firstNotNullOfOrNull {
            runCatching { packageManager.getLaunchIntentForPackage(it) }.getOrNull()
        }
        if (launch != null && runCatching { startActivity(launch) }.isSuccess) return
        openDisplaySettings()
    }

    private fun openDeveloperSettings() {
        if (runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }.isSuccess) return
        open(Intent(Settings.ACTION_SETTINGS))
    }

    private fun openLocaleSettings() {
        if (runCatching { startActivity(Intent(Settings.ACTION_LOCALE_SETTINGS)) }.isSuccess) return
        open(Intent(Settings.ACTION_SETTINGS))
    }

    private fun view(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    private fun open(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { toast(R.string.no_app_to_open) }
    }

    /** 自动检查更新时判断当前是否 Wi-Fi，移动数据下省一次流量。 */
    /**
     * 仅 Wi-Fi 检查更新时用。ACCESS_NETWORK_STATE 已在 Manifest 声明；
     * 个别 ROM 仍可能拦截系统服务，这时保守跳过自动检查，绝不让启动流程崩掉，
     * 用户仍可在更新页手动检查。
     */
    private fun onWifi(): Boolean = try {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    } catch (error: Exception) {
        android.util.Log.w("M7AUpdate", "无法读取网络状态，跳过仅 Wi-Fi 自动检查", error)
        false
    }

    private fun toast(message: Int) = Toast.makeText(this, tr(message), Toast.LENGTH_SHORT).show()

    companion object {
        // 与 res/xml/feedback_paths.xml 的 cache-path 一致。
        private const val FEEDBACK_FOLDER = "feedback"
        /** 本二改维护者接收反馈的邮箱。 */
        private const val FEEDBACK_EMAIL = "wwhhrr0115@outlook.com"
        private const val PROJECT_PAGE = "https://github.com/whr0115/March7thAssistant-Android"
        private var askedForNotifications = false
    }
}

/** 旋转和多窗口调整沿用同一套连点窗口与动画时钟，重新启动应用时只恢复已保存的选择。 */
internal class AppearanceViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("ui", Application.MODE_PRIVATE)
    private val writes = Mutex()
    private var appearance: Appearance? = null

    fun load(preview: Boolean, previewTheme: ThemeMode?): Appearance = appearance ?: Appearance(
        savedTheme = previewTheme ?: ThemeMode.entries.firstOrNull { it.name == prefs.getString("theme", null) } ?: ThemeMode.SYSTEM,
        unlocked = prefs.getBoolean("evernight_unlocked", false) || previewTheme == ThemeMode.EVERNIGHT,
        shortcutUsed = prefs.getBoolean("evernight_shortcut_used", false),
        saveTheme = { theme, unlocked, done ->
            if (preview) done(true) else viewModelScope.launch {
                writes.withLock {
                    val saved = withContext(Dispatchers.IO) {
                        val previous = prefs.getString("theme", null)
                        val wasUnlocked = prefs.getBoolean("evernight_unlocked", false)
                        val ok = prefs.edit().putString("theme", theme.name).putBoolean("evernight_unlocked", unlocked).commit()
                        // commit 失败时 SharedPreferences 也会改内存值，须一起还原。
                        if (!ok) prefs.edit().putString("theme", previous).putBoolean("evernight_unlocked", wasUnlocked).apply()
                        ok
                    }
                    done(saved)
                    if (!saved) Toast.makeText(app, R.string.theme_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        saveShortcutUsed = { if (!preview) prefs.edit().putBoolean("evernight_shortcut_used", true).apply() },
    ).also { appearance = it }
}

internal class AndroidUpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = UpdatePreferences(application)
    private val packages = UpdateApkStore(application, BuildConfig.VERSION_NAME)
    private val cleanup = viewModelScope.launch { packages.cleanAfterStartup() }
    private val checker = UpdateCheckController(
        scope = viewModelScope,
        initialChannel = preferences.channel,
        installedVersion = BuildConfig.VERSION_NAME,
        findRelease = { channel ->
            cleanup.join()
            GitHubUpdateReleases.latest(channel)
        },
        saveChannel = { preferences.channel = it },
        initialDetectedVersion = preferences.detectedVersion,
        saveDetectedVersion = preferences::setDetectedVersion,
        restorePackage = packages::restore,
    )
    val updater = AndroidAppUpdater(viewModelScope, checker, packages)

    // 自动检查改由 MainActivity 在 Wi-Fi 条件下触发，手动检查不受影响。
}
