package top.m7a

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.RingtoneManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 启动日志与闪退日志：单独写进应用私有目录 files/crash/，不混入统一运行日志。
 * 闪退时自动导出到公共 Download 并发通知，用户点通知即可拿去反馈。
 */
object CrashLog {
    private const val CHANNEL = "m7a-crash"
    private const val NOTIFICATION_ID = 7301

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val text = buildReport(app, thread, error)
            runCatching { appendPrivate(app, text) }
            runCatching { exportAndNotify(app, text) }
            previous?.uncaughtException(thread, error)
        }
        runCatching { appendPrivate(app, "启动 ${stamp()} | ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE}\n") }
    }

    /** 无法打开 / 启动失败的日志也单独记，不进统一日志。 */
    fun startupFailure(context: Context, where: String, error: Throwable) {
        runCatching {
            appendPrivate(context.applicationContext, "启动异常 $where ${stamp()}\n${error.stackTraceToString()}\n")
        }
    }

    fun crashFiles(context: Context): List<File> =
        runCatching {
            val dir = File(context.filesDir, "crash").apply { mkdirs() }
            (dir.listFiles()?.filter { it.isFile && it.name.endsWith(".log") } ?: emptyList())
                .sortedByDescending { it.lastModified() }
        }.getOrDefault(emptyList())

    private fun buildReport(context: Context, thread: Thread, error: Throwable): String = buildString {
        append("三月七小助手 闪退日志\n")
        append("时间：${stamp()}\n")
        append("版本：${runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "未知"}\n")
        append("设备：${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n")
        append("线程：${thread.name}\n\n")
        append(error.stackTraceToString())
    }

    private fun appendPrivate(context: Context, text: String) {
        val dir = File(context.filesDir, "crash").apply { mkdirs() }
        File(dir, "startup.log").appendText(text)
        val f = File(dir, "startup.log")
        if (f.length() > 512 * 1024) {
            File(dir, "startup.prev.log").writeText(f.readText().takeLast(256 * 1024))
            f.writeText(text)
        }
    }

    /** 手动把私有目录的启动/闪退日志合出一份到 Download。 */
    fun exportAll(context: Context): String? {
        val name = "m7a-crash-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(Date())}.log"
        val text = buildString {
            append("三月七小助手 启动与闪退日志\n")
            for (file in crashFiles(context)) {
                append("=== ${file.name} ===\n")
                append(runCatching { file.readText() }.getOrDefault(""))
                append("\n")
            }
        }
        return if (exportToDownload(context, name, text)) name else null
    }

    private fun exportToDownload(context: Context, name: String, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return false
            context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            return true
        }
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return runCatching { dir.mkdirs(); File(dir, name).writeText(text) }.isSuccess
    }

    private fun exportAndNotify(context: Context, text: String) {
        val name = "m7a-crash-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(Date())}.log"
        val exported = exportToDownload(context, name, text)

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL, "闪退日志", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "应用闪退时自动导出日志到 Download"
                        enableVibration(true)
                        lightColor = Color.MAGENTA
                    }
                )
            }
        }
        val intent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(context, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(context)
        }
        val notification = builder
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("三月七小助手闪退了")
            .setContentText(if (exported) "日志已保存到 Download/$name，点开可反馈" else "日志已存到应用私有目录")
            .setStyle(android.app.Notification.BigTextStyle().bigText(
                if (exported) "日志已自动导出到 Download/$name，点通知回应用，在「日志」页也能找到。"
                else "日志写入失败，请在「日志」页手动导出。"))
            .setContentIntent(intent)
            .setAutoCancel(true)
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private fun stamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
}
