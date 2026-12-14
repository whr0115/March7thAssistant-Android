package top.m7a

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 米游社虚拟屏自动化的 Kotlin 侧宿主。
 * 复用三月七现有的设备端服务（Shizuku / Root / ADB 直连）和 Chaquopy 里的 OCR，
 * 把米游社拉进一块独立的竖屏虚拟屏，所有点击都发生在虚拟屏上。
 */
internal class MiyousheRunner(private val context: Context) {
    val lines = MutableStateFlow<List<String>>(emptyList())
    val result = MutableStateFlow<String?>(null)
    val running = MutableStateFlow(false)
    private val cancelled = AtomicBoolean(false)

    fun cancel() { cancelled.set(true) }

    /** 与 TaskController.prepareRuntime 同一套工作目录，两个入口共用一份解压结果。 */
    private fun prepareRuntime(): File {
        val workspace = File(context.filesDir, "project").apply { mkdirs() }
        if (!Python.isStarted()) {
            for (directory in listOf("assets", "module", "tasks", "utils")) {
                check(File(workspace, directory).deleteRecursively())
            }
            ZipInputStream(context.assets.open("project.zip").buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val target = File(workspace, entry.name).canonicalFile
                    check(target.toPath().startsWith(workspace.canonicalFile.toPath()))
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { zip.copyTo(it) }
                    }
                }
            }
            Python.start(AndroidPlatform(context))
        }
        return workspace
    }

    fun execute(mode: String): String {
        cancelled.set(false)
        lines.value = emptyList()
        result.value = null
        running.value = true
        val bridge = Bridge()
        var lease: DeviceLease? = null
        try {
            val workspace = prepareRuntime()
            val controller = TaskController.get(context)
            val privilege = controller.state.value.privilege
            val token = if (privilege == Privilege.ADB_DIRECT) controller.adbDirectToken else newToken()
            lease = DeviceAccess(context, bridge::trace)
                .open(privilege, token) { cancelled.get() }
            val module = Python.getInstance().getModule("miyoushe_task")
            return module.callAttr(
                "run", workspace.path, lease.port, token, mode, bridge,
            ).toString()
        } catch (error: Exception) {
            val message = "米游社自动化启动失败：${error.message}"
            bridge.trace(message)
            result.value = Json.encode(mapOf("error" to message))
            return "runtime_error"
        } finally {
            try { lease?.close() } catch (_: Exception) {}
            running.value = false
        }
    }

    /** 由 Python 按成员名回调；release 混淆规则里保留这些方法的名字。 */
    inner class Bridge {
        fun isCancelled(): Boolean = cancelled.get()

        fun trace(text: String) = append(text)

        @Suppress("UNUSED_PARAMETER")
        fun log(timeMs: Long, level: String, category: String, text: String, title: Boolean) = append(text)

        fun result(json: String) { this@MiyousheRunner.result.value = json }
        fun ocrStarting() = append("正在准备文字识别…")
        fun ocrReady(ms: Long) = append("文字识别就绪，用时 ${ms}ms")
        fun displayReady(id: Int) = append("虚拟屏已创建 display=$id")

        private fun append(text: String) {
            lines.value = (lines.value + text).takeLast(160)
            MiyousheLog.log(text)
        }
    }
}
