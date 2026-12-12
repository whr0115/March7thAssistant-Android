package top.m7a

import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import rikka.shizuku.Shizuku
import rikka.sui.Sui
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

enum class Privilege { SHIZUKU, ROOT, ADB_DIRECT }

/**
 * 授权引导页里可见的四种「办理方式」。执行时仍只落到三个 Privilege：
 * WIRELESS 由小助手自己完成 Android 11+ 无线调试配对并拉起设备端服务，
 * 成功后走 ADB_DIRECT；COMMAND 是兜底的手动命令直连。
 * 分开只为让界面能按检测结果动态排序。
 */
enum class GuideMethod(val privilege: Privilege) {
    SHIZUKU(Privilege.SHIZUKU),
    ROOT(Privilege.ROOT),
    WIRELESS(Privilege.ADB_DIRECT),
    COMMAND(Privilege.ADB_DIRECT),
}

/** ADB 直连的固定本机端口。只绑 127.0.0.1，外部机器连不上。 */
const val ADB_DIRECT_PORT = 27333
enum class PermissionState { NOT_CHECKED, CHECKING, NOT_INSTALLED, NOT_RUNNING, NOT_AUTHORIZED, READY }

internal class DeviceFailure(val code: String, detail: String? = null) :
    IOException(if (detail == null) code else "$code ($detail)")

internal fun newToken(): String = Base64.encodeToString(
    ByteArray(32).also(SecureRandom()::nextBytes),
    Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE
)

internal fun Context.hasPackage(packageName: String): Boolean = try {
    packageManager.getPackageInfo(packageName, 0)
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}

internal fun shizukuPermissionState(
    hasProvider: () -> Boolean,
    pingBinder: () -> Boolean = Shizuku::pingBinder,
    isAuthorized: () -> Boolean = {
        Shizuku.getVersion() >= 13 && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    },
): PermissionState = runCatching {
    // Sui 没有管理 APK，其他兼容实现也不需要安装原版 Shizuku。
    if (pingBinder()) {
        if (isAuthorized()) PermissionState.READY else PermissionState.NOT_AUTHORIZED
    } else {
        if (hasProvider()) PermissionState.NOT_RUNNING else PermissionState.NOT_INSTALLED
    }
}.getOrDefault(PermissionState.NOT_RUNNING)

internal fun Context.shizukuPermission(): PermissionState = shizukuPermissionState(
    hasProvider = { Sui.isSui() || DeviceAccess.SHIZUKU_MANAGER_PACKAGES.any(::hasPackage) },
)

internal interface DeviceLease : Closeable {
    val port: Int
    fun diagnostic(reason: String): String = reason
}

/**
 * 不装 Shizuku 的直连通道。
 * 普通 App 不能以 shell UID 起进程，所以服务必须由用户在电脑 ADB / 无线调试 /
 * Termux 里执行一次命令拉起（见引导页）。App 只做「探测 + 连已存在的服务」，
 * 不尝试自举 ADB 权限，也不碰回环 adbd。
 */
internal class AdbDirectAccess(private val trace: (String) -> Unit = {}) {
    /**
     * 零连接探测：设备端 app_process 是单会话服务，客户端一断开它就退出、
     * 由 while 循环 sleep 1 秒重拉。用 Socket.connect() 探一次再关掉，等于
     * 每次都把服务踢下线 1 秒（v2026.12.25 日志里的恢复风暴就是这个）。
     * 改成尝试 bind 同一端口：bind 成功说明没人监听，bind 失败说明服务在。
     * 与 AdbMdns.isPortListening 同一手法，全程不碰设备端服务的连接。
     */
    private fun reachable(): Boolean = try {
        ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", ADB_DIRECT_PORT), 1) }
        false
    } catch (_: IOException) {
        true
    }

    fun state(): PermissionState =
        if (reachable()) PermissionState.READY else PermissionState.NOT_RUNNING

    fun open(cancelled: () -> Boolean): DeviceLease {
        // 一轮跑完后服务会自行退出，循环脚本约 1 秒后拉起新实例；这里等它回来，
        // 避免紧接着开第二轮时误报「未连接」。
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            if (cancelled()) throw DeviceFailure("stopped", "ADB 直连等待被取消")
            if (reachable()) {
                trace("ADB 直连已连上 127.0.0.1:$ADB_DIRECT_PORT")
                return object : DeviceLease {
                    override val port = ADB_DIRECT_PORT
                    // Python 断开 TCP 后服务自行结束，循环脚本负责重启；这里不需要杀进程。
                    override fun close() = Unit
                }
            }
            Thread.sleep(250)
        }
        throw DeviceFailure(
            "permission_unavailable",
            "ADB 直连服务未启动，请先在电脑 / 无线调试 / Termux 执行引导页里的那条命令",
        )
    }

    /** 直连模式没有独立的音频恢复进程；设备端实例重启时会自行还原。 */
    fun recoverAudio() = Unit
}

internal val Context.deviceServiceLauncher: File
    get() = File(applicationInfo.nativeLibraryDir, "libm7a_launcher.so")

internal class DeviceAccess(private val context: Context, trace: (String) -> Unit) {
    private val root = RootAccess(context.deviceServiceLauncher, trace = trace)
    private val shizuku = ShizukuAccess({ audio -> startShizukuProcess(context, audio, trace) }, trace)
    private val adbDirect = AdbDirectAccess(trace)

    fun state(privilege: Privilege): PermissionState = when (privilege) {
        Privilege.ROOT -> root.permission
        Privilege.SHIZUKU -> context.shizukuPermission()
        Privilege.ADB_DIRECT -> adbDirect.state()
    }

    fun requestShizukuPermission() {
        if (state(Privilege.SHIZUKU) == PermissionState.NOT_AUTHORIZED && Shizuku.getVersion() >= 13) {
            Shizuku.requestPermission(PERMISSION_REQUEST)
        }
    }

    fun probeRoot() = root.probe()

    fun open(privilege: Privilege, token: String, cancelled: () -> Boolean): DeviceLease = when (privilege) {
        Privilege.SHIZUKU -> shizuku.open(token, cancelled)
        Privilege.ROOT -> root.open(context.applicationInfo.sourceDir, token, cancelled)
        Privilege.ADB_DIRECT -> adbDirect.open(cancelled)
    }

    fun recoverAudio(privilege: Privilege) = when (privilege) {
        Privilege.SHIZUKU -> shizuku.recoverAudio()
        Privilege.ROOT -> root.recoverAudio(context.applicationInfo.sourceDir)
        Privilege.ADB_DIRECT -> adbDirect.recoverAudio()
    }

    companion object {
        val SHIZUKU_MANAGER_PACKAGES = listOf(
            // 用户自己的 Shizuku-Zako（当前为 AxManager / Axeron，兼容 Shizuku API）。
            "frb.axeron.manager",
            "moe.shizuku.privileged.api", // 原版、Shizuku Next 和兼容占位包共用此包名。
            "roro.stellar.manager",
            "kerneldroid.nightzuku",
            "com.hamondev.shevery",
            "com.churan.shizako",
            "eu.darken.porter",
        )
        const val PERMISSION_REQUEST = 1802
    }
}
