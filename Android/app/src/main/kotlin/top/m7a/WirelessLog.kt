package top.m7a

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 无线调试专用日志，和任务日志完全分开：
 *  · 只写 App 私有目录 files/wireless/，不进反馈 zip、不上传任何服务器；
 *  · 每次开始写一段「新一轮」分隔和设备信息，之后按时间顺序记录端口发现、配对提交、
 *    SPAKE2/TLS、ADB 连接、启动设备端服务、服务可达性，以及完整异常堆栈；
 *  · 想给维护者看时点「保存无线调试日志」，一键复制到公共 Download 目录。
 *
 * 纯 JVM 单测里不调用 attach()，所有 log() 直接返回，不会碰 Android API。
 */
object WirelessLog {

    private const val DIR = "wireless"
    private const val CURRENT = "wireless-pairing.log"
    private const val PREVIOUS = "wireless-pairing.previous.log"
    private const val MAX_BYTES = 512L * 1024
    private val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val fileTime = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)

    @Volatile
    private var app: Context? = null

    fun attach(context: Context) {
        app = context.applicationContext
    }

    private fun directory(context: Context): File =
        File(context.filesDir, DIR).apply { if (!isDirectory) mkdirs() }

    private fun current(context: Context) = File(directory(context), CURRENT)
    private fun previous(context: Context) = File(directory(context), PREVIOUS)

    /** 每次进引导页 / 重新开始时写一段头，把多次尝试分开看。 */
    @Synchronized
    fun begin(context: Context) {
        attach(context)
        val device = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        write(context, "\n===== 新一轮无线调试 ${stamp()} =====\n设备：$device\n版本：${versionName(context)}\n")
    }

    /** 一步一行；配对码只记长度不记明文；error 非空时附异常与堆栈。 */
    @Synchronized
    fun log(step: String, detail: String = "", error: Throwable? = null) {
        val context = app ?: return
        runCatching {
            val text = buildString {
                append('[').append(stamp()).append("] ").append(step)
                if (detail.isNotEmpty()) append(" | ").append(detail)
                append('\n')
                error?.let { e ->
                    append("    ").append(e.javaClass.name).append(": ").append(e.message ?: "").append('\n')
                    e.stackTrace.take(12).forEach { append("    at ").append(it).append('\n') }
                    e.cause?.let {
                        append("    caused by ").append(it.javaClass.name).append(": ")
                            .append(it.message ?: "").append('\n')
                    }
                }
            }
            write(context, text)
        }
    }

    @Synchronized
    private fun write(context: Context, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val now = current(context)
        if (now.length() + bytes.size > MAX_BYTES) {
            previous(context).delete()
            if (!now.renameTo(previous(context))) now.delete()
        }
        now.appendBytes(bytes)
    }

    /** 合并旧 + 当前两份，前面加一段可读说明。 */
    @Synchronized
    fun content(context: Context): ByteArray {
        val head = buildString {
            append("三月七小助手 · 无线调试独立日志\n")
            append("导出时间：").append(stamp()).append('\n')
            append("设备：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
            append("说明：按时间顺序记录端口发现、配对提交、SPAKE2/TLS、ADB 连接、启动设备端服务与服务可达性；\n")
            append("      每行 [时间] 步骤 | 细节，异常附堆栈；配对码只记长度，不记明文。\n")
            append("      日志原文件在 App 私有目录 files/wireless/，本文件由「保存无线调试日志」导出。\n\n")
            append("================ 原始记录（旧 → 新） ================\n\n")
        }.toByteArray(Charsets.UTF_8)
        val stream = ByteArrayOutputStream()
        stream.write(head)
        for (file in listOf(previous(context), current(context)).filter { it.isFile && it.length() > 0 }) {
            stream.write("\n---- ${file.name} ----\n".toByteArray(Charsets.UTF_8))
            file.inputStream().use { it.copyTo(stream) }
        }
        return stream.toByteArray()
    }

    /** 复制到公共 Download；成功返回可读位置，失败抛异常由界面提示。 */
    fun export(context: Context): String {
        val name = "m7a-wireless-${Instant.now().atZone(ZoneId.systemDefault()).format(fileTime)}.log"
        val bytes = content(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { exportToDownloads(context, name, bytes) }.getOrNull()?.let { return "Download/$name" }
        }
        // 低版本或 MediaStore 失败：退到应用专属外部 Download 目录，无需权限、文件管理器可见。
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "exported").apply { mkdirs() }
        if (!dir.isDirectory) dir.mkdirs()
        val file = File(dir, name)
        file.writeBytes(bytes)
        return file.absolutePath
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun exportToDownloads(context: Context, name: String, bytes: ByteArray): String? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return null
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        context.contentResolver.update(uri, values, null, null)
        return name
    }

    @Suppress("DEPRECATION")
    private fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    private fun stamp(): String = Instant.now().atZone(ZoneId.systemDefault()).format(clock)
}
