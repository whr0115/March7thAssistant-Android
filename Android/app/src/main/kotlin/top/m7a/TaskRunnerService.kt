package top.m7a

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.os.Build
import android.content.Context
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import android.util.Log
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import top.m7a.ui.title

internal fun Context.tr(id: Int, vararg args: Any): String = getString(id, *args)

internal val TaskPhase.label: Int
    get() = when (this) {
        TaskPhase.IDLE -> R.string.phase_idle
        TaskPhase.PREPARING -> R.string.phase_preparing
        TaskPhase.WAITING_FOR_GAME -> R.string.phase_waiting
        TaskPhase.RUNNING -> R.string.phase_running
        TaskPhase.STOPPING -> R.string.phase_stopping
        TaskPhase.CLEANING -> R.string.phase_cleaning
        TaskPhase.SUCCEEDED -> R.string.phase_succeeded
        TaskPhase.STOPPED -> R.string.phase_stopped
        TaskPhase.FAILED -> R.string.phase_failed
    }

class TaskRunnerService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val controller by lazy { TaskController.get(this) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            controller.stop()
            if (!foreground) stopSelf()
            return START_NOT_STICKY
        }
        if (foreground) return START_NOT_STICKY

        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, tr(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        )
        notifications.createNotificationChannel(
            NotificationChannel(
                PAID_QUEUE_CHANNEL, tr(R.string.notification_paid_queue_channel), NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 150, 120, 150)
            }
        )
        startForeground(NOTIFICATION_ID, notification(controller.state.value))
        foreground = true
        if (!controller.begin(::finish)) {
            finish()
            return START_NOT_STICKY
        }
        scope.launch {
            controller.state.collect {
                if (foreground && it.busy) notifications.notify(NOTIFICATION_ID, notification(it))
            }
        }
        scope.launch {
            controller.paidQueue.collect { minutes ->
                if (!foreground) return@collect
                if (minutes == null) {
                    notifications.cancel(PAID_QUEUE_NOTIFICATION_ID)
                } else if (paidQueueNotificationsEnabled()) {
                    notifications.notify(PAID_QUEUE_NOTIFICATION_ID, paidQueueNotification(minutes))
                } else {
                    // 系统通知或「排队提示」渠道被手动关掉时，App 内弹窗仍在；写一行日志别让它静默丢失。
                    Log.w("M7ATask", "排队提示通知不可用：系统通知或「排队提示」渠道被关闭")
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun finish() {
        foreground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        runCatching { notifications.cancel(PAID_QUEUE_NOTIFICATION_ID) }
        stopSelf()
    }

    /** 排队提示能否真的出现在通知栏：权限 + 渠道都要开着。 */
    private fun paidQueueNotificationsEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= 24 && !notifications.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = notifications.getNotificationChannel(PAID_QUEUE_CHANNEL)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        return true
    }

    /** 排队时间过长时，除了 App 内弹窗，再发一条通知，方便用户离开 App 后看到。 */
    private fun paidQueueNotification(minutes: Int): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val view = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val text = tr(R.string.notification_paid_queue_text, minutes)
        return Notification.Builder(this, PAID_QUEUE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_task)
            .setContentTitle(tr(R.string.notification_paid_queue_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(view)
            .setAutoCancel(true)
            .build()
    }

    override fun onDestroy() {
        if (foreground) controller.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(state: TaskState): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val view = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, TaskRunnerService::class.java).setAction(ACTION_STOP), flags
        )
        val step = when (state.phase) {
            TaskPhase.WAITING_FOR_GAME -> 1
            TaskPhase.RUNNING -> 2
            TaskPhase.CLEANING -> 3
            else -> 0
        }
        val current = state.steps.progress()?.takeIf { state.phase == TaskPhase.RUNNING }
        val text = if (current == null) {
            tr(state.phase.label)
        } else {
            val name = current.step.step?.let { tr(it.title) } ?: current.step.name
            tr(R.string.notification_step, name, current.number, current.total)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_task)
            .setContentTitle(tr(state.task.title))
            .setContentText(text)
            .setContentIntent(view)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(3, step, state.phase == TaskPhase.STOPPING)
            .addAction(Notification.Action.Builder(null, tr(R.string.stop), stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "daily_task"
        private const val PAID_QUEUE_CHANNEL = "paid_queue"
        /** 让 TaskController 在弹窗时也能核对同一个通知渠道（与上面 PAID_QUEUE_CHANNEL 同值）。 */
        const val PAID_QUEUE_CHANNEL_FOR_CHECK = "paid_queue"
        private const val NOTIFICATION_ID = 2
        private const val PAID_QUEUE_NOTIFICATION_ID = 4
        private const val ACTION_STOP = BuildConfig.APPLICATION_ID + ".STOP_TASK"
    }
}
