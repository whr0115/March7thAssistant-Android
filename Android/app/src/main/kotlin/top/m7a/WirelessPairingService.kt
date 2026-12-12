package top.m7a

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val TAG = "M7AWirelessNotify"

/**
 * 无线调试配对的常驻通知。用户不必在系统「配对码」弹窗和小助手之间来回切：
 * 这条通知会一直挂在通知栏（还会以 heads-up 覆盖在设置页上方），6 位码
 * 直接填在通知里点「确定」，连上之后再点通知返回本应用。
 *
 * 交互顺序与 Shizuku 一致：前台服务 → 发现配对端口 → 通知里出现输入框 →
 * RemoteInput 回传 → SPAKE2 配对 → 拉起设备端服务 → 通知变成「返回小助手」。
 */
class WirelessPairingService : Service() {

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var collecting = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, tr(R.string.wireless_notify_channel),
                NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                setAllowBubbles(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        WirelessLog.log("service.onStartCommand", "action=${intent?.action} phase=${WirelessPairing.state.value.phase}")
        when (intent?.action) {
            ACTION_STOP -> {
                WirelessPairing.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REPLY -> {
                // 服务可能被系统回收后由 RemoteInput 重新拉起：只恢复状态机，
                // 绝不能把已经发现的配对端口清掉（旧实现会 start() 重置成 -1）。
                WirelessPairing.resume(this, savedShell(intent))
                val results = RemoteInput.getResultsFromIntent(intent)
                // 不同 ROM 把 RemoteInput 结果放在不同位置，三处都试一遍。
                val code = normalizePairingCode(
                    results?.getCharSequence(REMOTE_INPUT_KEY),
                    intent.getCharSequenceExtra(REMOTE_INPUT_KEY),
                    intent.extras?.getCharSequence(REMOTE_INPUT_KEY),
                )
                val port = intent.getIntExtra(EXTRA_PORT, -1)
                Log.i(TAG, "收到通知栏配对提交，端口=$port，码长度=${code.length}")
                WirelessLog.log("notify.reply",
                    "port=$port codeLen=${code.length} phase=${WirelessPairing.state.value.phase} savedPairingPort=${WirelessPairing.state.value.pairingPort}")
                if (WirelessPairing.state.value.phase != WirelessPhase.READY) {
                    if (code.isBlank()) {
                        WirelessPairing.reportMissingCode()
                    } else {
                        WirelessPairing.submitCode(code, port)
                    }
                }
            }
            ACTION_RETRY -> WirelessPairing.restart(this, savedShell(intent))
            ACTION_START, null -> ensureStarted(intent)
            else -> return START_NOT_STICKY
        }

        val notification = notificationFor(WirelessPairing.state.value)
        try {
            startForeground(NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST)
        } catch (error: Throwable) {
            // 后台启动被限制时（Android 12+）退化为普通通知，输入框仍可用。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                error is ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "前台服务被限制，退化为普通通知", error)
                WirelessLog.log("notify.startForegroundLimited", "", error)
                notifications.notify(NOTIFICATION_ID, notification)
            } else {
                Log.w(TAG, "startForeground 失败", error)
                WirelessLog.log("notify.startForegroundFailed", "", error)
            }
        }
        collectState()
        return START_NOT_STICKY
    }

    private fun savedShell(intent: Intent?): String {
        val shell = intent?.getStringExtra(EXTRA_SHELL)?.takeIf { it.isNotBlank() }
            ?: getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(EXTRA_SHELL, null).orEmpty()
        if (shell.isNotBlank()) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(EXTRA_SHELL, shell).apply()
        }
        return shell
    }

    private fun ensureStarted(intent: Intent?) {
        val shell = savedShell(intent)
        val phase = WirelessPairing.state.value.phase
        WirelessLog.log("service.ensureStarted",
            "active=${WirelessPairing.isActive()} phase=$phase shellLen=${shell.length}")
        // 已就绪时点通知回 App 会再发 ACTION_START。以前这里直接 recover()，
        // 于是「回应用」这个动作本身就成了恢复风暴的一个入口（真机日志
        // 21:59:58 / 22:00:05）。恢复交给 guard 和用户按钮，这里只重发通知。
        if (phase == WirelessPhase.READY) {
            WirelessLog.log("service.readyReturn", "phase=READY")
            return
        }
        if (!WirelessPairing.isActive() && shell.isNotBlank()) {
            WirelessPairing.start(this, shell)
        }
    }

    /** 状态机每变一次就重发通知；服务不依赖 Activity 是否在前台。 */
    private fun collectState() {
        if (collecting) return
        collecting = true
        scope.launch {
            WirelessPairing.state.collect { state ->
                WirelessLog.log("notify.state",
                    "phase=${state.phase} pairingPort=${state.pairingPort} connectPort=${state.connectPort} message=${state.message.take(200)}")
                notifications.notify(NOTIFICATION_ID, notificationFor(state))
                if (state.phase == WirelessPhase.READY) {
                    // 前台服务必须留着：设备端服务靠 App 进程里的 ADB stream 活着。
                    // 一退前台服务，HONOR 就会回收进程/Activity → stream 断开 →
                    // adbd 关流 → 27333 死；用户点通知回 App 还会像冷启动一样
                    // 弹「非官方二改免责提示」。就绪通知上给一个「停止」action 主动断。
                    WirelessLog.log("notify.keepForeground", "phase=READY")
                }
            }
        }
    }

    // ---------------- 通知 ----------------

    private fun notificationFor(state: WirelessPairingState): Notification = when {
        state.phase == WirelessPhase.READY -> readyNotification(state)
        state.phase == WirelessPhase.FAILED -> failedNotification(state)
        state.phase == WirelessPhase.PAIRING || state.phase == WirelessPhase.STARTING ->
            progressNotification(
                tr(R.string.wireless_notify_working_title),
                state.message.ifBlank { tr(R.string.wireless_notify_working_text) },
            )
        state.pairingPort > 0 -> inputNotification(state.pairingPort, state.message)
        else -> searchingNotification(state.message)
    }

    private fun builder(title: String, text: String): Notification.Builder =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_task)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(appPendingIntent())

    private fun progressNotification(title: String, text: String): Notification =
        builder(title, text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .addAction(stopAction())
            .build()

    private fun searchingNotification(message: String): Notification =
        builder(
            tr(R.string.wireless_notify_searching_title),
            message.ifBlank { tr(R.string.wireless_notify_searching_text) },
        )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .addAction(settingsAction())
            .addAction(stopAction())
            .build()

    /**
     * 关键：不加 setOnlyAlertOnce，让通知在「配对端口出现」时再次以 heads-up 弹出，
     * 覆盖在系统设置页的配对码弹窗上方，用户不必离开那页。
     */
    private fun inputNotification(port: Int, message: String): Notification {
        // 之前只把「配对失败」前缀的消息贴出来，超时 / 端口变化 / 异常全被吞掉，
        // 用户只看到「又要输一遍」。现在任何状态原因都原样显示。
        val text = buildString {
            append(tr(R.string.wireless_notify_found_text))
            if (message.isNotBlank() && !message.startsWith(tr(R.string.wireless_notify_found_text))) {
                append("\n").append(message)
            }
        }
        return builder(tr(R.string.wireless_notify_found_title), text)
            .setOngoing(true)
            .addAction(replyAction(port))
            .addAction(stopAction())
            .build()
    }

    private fun failedNotification(state: WirelessPairingState): Notification {
        // 失败时标题就是「配对失败」、正文给完整原因，同时保留输入框方便直接重输。
        // 旧实现端口还在时直接退化成 inputNotification，把失败标题和原因都藏了。
        return builder(
            tr(R.string.wireless_notify_failed_title),
            state.message.ifBlank { tr(R.string.wireless_notify_searching_text) },
        )
            .setOngoing(true)
            .apply { if (state.pairingPort > 0) addAction(replyAction(state.pairingPort)) }
            .addAction(retryAction())
            .addAction(settingsAction())
            .addAction(stopAction())
            .build()
    }

    private fun readyNotification(state: WirelessPairingState): Notification =
        builder(tr(R.string.wireless_notify_ready_title),
            state.message.ifBlank { tr(R.string.wireless_notify_ready_text) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(stopAction())
            .build()

    private fun replyAction(port: Int): Notification.Action {
        val remoteInput = RemoteInput.Builder(REMOTE_INPUT_KEY)
            .setLabel(tr(R.string.wireless_notify_code_label))
            .build()
        // MUTABLE 是 RemoteInput 注入结果的硬要求；UPDATE_CURRENT 把当前端口带进来。
        val pending = PendingIntent.getForegroundService(
            this, REPLY_REQUEST_CODE,
            Intent(this, WirelessPairingService::class.java)
                .setAction(ACTION_REPLY)
                .putExtra(EXTRA_PORT, port),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(null, tr(R.string.wireless_notify_action_pair), pending)
            .addRemoteInput(remoteInput)
            .build()
    }

    private fun settingsAction(): Notification.Action =
        Notification.Action.Builder(null, tr(R.string.wireless_notify_action_settings),
            PendingIntent.getActivity(this, SETTINGS_REQUEST_CODE,
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                PendingIntent.FLAG_IMMUTABLE)).build()

    private fun retryAction(): Notification.Action =
        Notification.Action.Builder(null, tr(R.string.wireless_notify_action_retry),
            servicePendingIntent(RETRY_REQUEST_CODE, ACTION_RETRY)).build()

    private fun stopAction(): Notification.Action =
        Notification.Action.Builder(null, tr(R.string.wireless_notify_action_stop),
            servicePendingIntent(STOP_REQUEST_CODE, ACTION_STOP)).build()

    private fun servicePendingIntent(code: Int, action: String) =
        PendingIntent.getService(this, code,
            Intent(this, WirelessPairingService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun appPendingIntent() =
        PendingIntent.getActivity(this, APP_REQUEST_CODE,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "wireless_pairing"
        const val NOTIFICATION_ID = 8
        const val PREFS = "m7a-wireless-pairing"
        const val EXTRA_SHELL = "shell"
        const val EXTRA_PORT = "port"
        const val REMOTE_INPUT_KEY = "wireless_pair_code"

        const val ACTION_START = BuildConfig.APPLICATION_ID + ".WIRELESS_START"
        const val ACTION_REPLY = BuildConfig.APPLICATION_ID + ".WIRELESS_REPLY"
        const val ACTION_RETRY = BuildConfig.APPLICATION_ID + ".WIRELESS_RETRY"
        const val ACTION_STOP = BuildConfig.APPLICATION_ID + ".WIRELESS_STOP"

        private const val APP_REQUEST_CODE = 81
        private const val SETTINGS_REQUEST_CODE = 82
        private const val REPLY_REQUEST_CODE = 83
        private const val RETRY_REQUEST_CODE = 84
        private const val STOP_REQUEST_CODE = 85

        /** 引导页用它把「打开无线调试」这一步和常驻通知一起拉起来。 */
        fun startIntent(context: Context, shell: String) =
            Intent(context, WirelessPairingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_SHELL, shell)

        fun stopIntent(context: Context) =
            Intent(context, WirelessPairingService::class.java).setAction(ACTION_STOP)
    }
}
