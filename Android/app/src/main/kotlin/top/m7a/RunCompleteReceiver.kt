package top.m7a

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 任务完成通知里「不用，关停」的回执：只清掉通知，游戏已在收尾时退出。 */
class RunCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DISMISS) return
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    companion object {
        const val CHANNEL = "run_complete"
        const val NOTIFICATION_ID = 6
        const val ACTION_DISMISS = BuildConfig.APPLICATION_ID + ".RUN_DONE_DISMISS"
    }
}
