package top.m7a

import android.content.Context
import android.os.Build
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

/** 网页版云游戏任务入口：把官方 webcloud_task.py 以 WEBVIEW_CLOUD 模式跑起来。
 *  与现有 ADB/虚拟屏任务侧（android_task.py）并存，互不干扰。 */
object WebCloudTaskLauncher {
    @Volatile private var running = false

    fun start(context: Context, task: String) {
        if (running) return
        running = true
        val app = context.applicationContext
        thread(name = "m7a-webcloud-task") {
            try {
                val workspace = prepareRuntime(app)
                val module = Python.getInstance().getModule("webcloud_task")
                val framesDir = File(app.filesDir, "webcloud-frames").apply { mkdirs() }
                val settings = module.callAttr("default_settings").toString()
                val result = module.callAttr(
                    "run", workspace.path, "", Build.VERSION.SDK_INT, Build.VERSION.RELEASE, Build.MODEL,
                    "x86_64" in Build.SUPPORTED_ABIS, task, settings, false, true, "zh_CN",
                    Bridge(app), framesDir.path, "WEBVIEW_CLOUD", null,
                ).toString()
                MiyousheLog.log("webcloud.task.done $task $result")
            } catch (e: Exception) {
                MiyousheLog.log("webcloud.task.failed $task ${e.message}")
            } finally {
                running = false
            }
        }
    }

    private fun prepareRuntime(context: Context): File {
        val workspace = File(context.filesDir, "project").apply { mkdirs() }
        if (!Python.isStarted()) {
            for (directory in listOf("assets", "module", "tasks", "utils")) {
                File(workspace, directory).deleteRecursively()
            }
            ZipInputStream(context.assets.open("project.zip").buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val target = File(workspace, entry.name).canonicalFile
                    check(target.toPath().startsWith(workspace.canonicalFile.toPath()))
                    if (entry.isDirectory) target.mkdirs()
                    else { target.parentFile?.mkdirs(); target.outputStream().use { zip.copyTo(it) } }
                }
            }
            Python.start(AndroidPlatform(context))
        }
        return workspace
    }

    /** Python 侧按成员名回调；方法保持 public 且不被混淆。 */
    class Bridge(private val context: Context) {
        @Volatile private var cancelled = false
        fun isCancelled(): Boolean = cancelled
        fun cancel() { cancelled = true }
        fun reportProgress(payload: String?) { MiyousheLog.log("webcloud.progress") }
        fun trace(text: String?) { if (!text.isNullOrBlank()) MiyousheLog.log(text.take(200)) }
        fun diagnostic(reason: String?) { MiyousheLog.log("webcloud.diag $reason") }
        fun appLog(level: Int, text: String?) { if (!text.isNullOrBlank()) MiyousheLog.log(text.take(200)) }
    }
}
