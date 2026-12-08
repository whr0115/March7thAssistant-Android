package top.m7a

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import top.m7a.adb.AdbClient
import top.m7a.adb.AdbKey
import top.m7a.adb.AdbMdns
import top.m7a.adb.AdbPairingClient
import top.m7a.adb.PreferenceAdbKeyStore
import java.net.InetSocketAddress
import java.net.Socket

private const val TAG = "M7AWireless"

enum class WirelessPhase {
    IDLE, DISCOVERING, WAITING_CODE, PAIRING, STARTING, READY, FAILED,
}

data class WirelessPairingState(
    val phase: WirelessPhase = WirelessPhase.IDLE,
    val pairingPort: Int = -1,
    val connectPort: Int = -1,
    val message: String = "",
)

/**
 * 让小助手自己完成 Android 11+ 无线调试激活：mDNS 找配对端口 → 用户输入 6 位码 →
 * SPAKE2 配对 → mDNS 找连接端口 → 通过 adbd 以 shell 身份拉起设备端服务 →
 * 之后复用现成的 ADB_DIRECT 通道连 127.0.0.1:27333。
 *
 * 系统边界：打开「无线调试」开关和读取系统显示的配对码必须由用户本人完成；
 * 普通 App 不能自举 shell 权限，所以这一步由 adbd 代执行，App 只做 ADB 客户端。
 * 全程不安装、不依赖第二个应用。
 */
object WirelessPairing {

    private val _state = MutableStateFlow(WirelessPairingState())
    val state: StateFlow<WirelessPairingState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appContext: Context? = null
    private var shellCommand: String = ""
    private var key: AdbKey? = null
    private var pairDns: AdbMdns? = null
    private var connectDns: AdbMdns? = null
    private var work: Job? = null

    fun start(context: Context, shell: String) {
        appContext = context.applicationContext
        shellCommand = shell
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            _state.value = WirelessPairingState(
                phase = WirelessPhase.FAILED,
                message = "当前系统低于 Android 11，没有无线调试。请改用 Shizuku 或最底部的命令直连。",
            )
            return
        }
        if (_state.value.phase == WirelessPhase.READY && reachable()) return
        stopDns()
        _state.value = WirelessPairingState(phase = WirelessPhase.DISCOVERING, message = "正在寻找无线调试的配对端口…")
        val ctx = appContext ?: return
        pairDns = AdbMdns(ctx, AdbMdns.TLS_PAIRING) { port ->
            _state.value = _state.value.copy(
                pairingPort = port,
                message = if (port > 0) "已找到配对端口 $port，请在通知栏里输入系统显示的 6 位配对码"
                          else "配对端口已消失，请重新点「使用配对码配对设备」",
            )
            // 失败后只要弹窗还开着（端口还在），就允许在通知里直接重输，别把用户赶回系统页。
            if (port > 0 && _state.value.phase in setOf(
                    WirelessPhase.DISCOVERING, WirelessPhase.WAITING_CODE, WirelessPhase.FAILED)) {
                _state.value = _state.value.copy(phase = WirelessPhase.WAITING_CODE,
                    message = "已找到配对端口 $port，请在通知栏里输入系统显示的 6 位配对码")
            }
        }.also { it.indefinite = true; it.start() }
        connectDns = AdbMdns(ctx, AdbMdns.TLS_CONNECT) { port ->
            _state.value = _state.value.copy(connectPort = port)
        }.also { it.indefinite = true; it.start() }
    }

    /** 配对码来自常驻通知的 RemoteInput（或应用内兜底输入框）。 */
    fun submitCode(code: String, portHint: Int = -1) {
        val ctx = appContext
        if (ctx == null || code.length != 6 || !code.all(Char::isDigit)) {
            _state.value = _state.value.copy(phase = WirelessPhase.FAILED, message = "配对码是 6 位数字，请重新输入")
            return
        }
        work?.cancel()
        work = scope.launch {
            try {
                _state.value = _state.value.copy(phase = WirelessPhase.PAIRING, message = "正在配对，请勿关闭无线调试页面…")
                // 端口仍在说明还是同一个系统弹窗，直接用通知里带来的端口；
                // 弹窗换过（端口变了）就等新端口，避免拿过期码去连旧端口。
                val pairingPort = if (portHint > 0 && _state.value.pairingPort == portHint) portHint
                                  else withTimeout(90_000) { awaitPairingPort() }
                val adbKey = key(ctx)
                val ok = AdbPairingClient("127.0.0.1", pairingPort, code, adbKey).use { it.start() }
                if (!ok) {
                    fail("配对失败：配对码可能已过期或输错，请重新点「使用配对码配对设备」再试一次")
                    return@launch
                }
                _state.value = _state.value.copy(phase = WirelessPhase.STARTING, message = "配对成功，正在启动设备端服务…")
                val connectPort = withTimeout(90_000) { awaitConnectPort() }
                AdbClient(adbKey, connectPort, "127.0.0.1").use { client ->
                    client.connect()
                    client.shellCommand(shellCommand)
                }
                withTimeout(60_000) {
                    while (!reachable()) delay(400)
                }
                _state.value = _state.value.copy(phase = WirelessPhase.READY, message = "已就绪：服务由小助手自己启动，可以回首页开始任务")
                stopDns()
            } catch (error: Throwable) {
                Log.w(TAG, "本机无线调试激活失败", error)
                fail(when (error) {
                    is kotlinx.coroutines.TimeoutCancellationException -> "等待超时：请确认无线调试仍开着、已连上 Wi-Fi，然后重新点「使用配对码配对设备」"
                    is UnsatisfiedLinkError -> "本机缺少配对所需的原生库，请改用 Shizuku 或命令直连"
                    else -> "激活失败：${error.message ?: "未知错误"}。可重试，或改用其它授权方式"
                })
            }
        }
    }

    /** 重新发现端口（通知里的「重试」/ 应用内兜底输入框都会用）。 */
    fun restart(context: Context, shell: String) {
        appContext = context.applicationContext
        shellCommand = shell
        work?.cancel()
        _state.value = WirelessPairingState(
            phase = WirelessPhase.DISCOVERING,
            message = "正在重新寻找配对端口…",
        )
        start(context, shell)
    }

    /** 重新输码 / 重试。 */
    fun retry() {
        val ctx = appContext ?: return
        restart(ctx, shellCommand)
    }

    fun stop() {
        work?.cancel(); work = null
        stopDns()
    }

    /** 前台服务判断状态机是否还活着（进程回收后会被 RemoteInput 重新拉起）。 */
    fun isActive(): Boolean = appContext != null && pairDns != null

    /** adbDirectCommand 外面包了一层 "adb shell \"…\""，这里剥壳给 adbd 的 sh -c 用。 */
    fun shellFromCommand(command: String): String {
        val quote = 34.toChar().toString()
        val backslash = 92.toChar().toString()
        val dollar = 36.toChar().toString()
        return command
            .removePrefix("adb shell " + quote)
            .removeSuffix(quote)
            .replace(backslash + dollar, dollar)
    }

    private fun fail(message: String) {
        _state.value = _state.value.copy(phase = WirelessPhase.FAILED, message = message)
    }

    private suspend fun awaitPairingPort(): Int {
        while (true) {
            val port = _state.value.pairingPort
            if (port > 0) return port
            delay(250)
        }
    }

    private suspend fun awaitConnectPort(): Int {
        while (true) {
            val port = _state.value.connectPort
            if (port > 0) return port
            delay(250)
        }
    }

    private fun key(context: Context): AdbKey = key ?: AdbKey(
        PreferenceAdbKeyStore(context.getSharedPreferences("m7a-adb-wifi", Context.MODE_PRIVATE)),
        "March7thAssistant",
    ).also { key = it }

    private fun reachable(): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", ADB_DIRECT_PORT), 300) }
        true
    }.getOrDefault(false)

    private fun stopDns() {
        runCatching { pairDns?.stop() }
        runCatching { connectDns?.stop() }
        pairDns = null; connectDns = null
    }
}
