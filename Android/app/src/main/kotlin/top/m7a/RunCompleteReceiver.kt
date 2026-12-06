package top.m7a

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 任务完成通知的两个按钮回执：接管游戏，或按关停处理。 */
class RunCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TAKE_OVER -> TaskController.get(context).resolveTakeOver(true)
            ACTION_DISMISS -> TaskController.get(context).resolveTakeOver(false)
            else -> return
        }
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    companion object {
        const val CHANNEL = "run_complete"
        const val NOTIFICATION_ID = 6
        const val ACTION_TAKE_OVER = BuildConfig.APPLICATION_ID + ".RUN_DONE_TAKE_OVER"
        const val ACTION_DISMISS = BuildConfig.APPLICATION_ID + ".RUN_DONE_DISMISS"
    }
}
