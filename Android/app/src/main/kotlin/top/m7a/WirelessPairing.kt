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
import top.m7a.adb.AdbPairingKeyMaterialException
import top.m7a.adb.PreferenceAdbKeyStore
import java.net.InetSocketAddress
import java.net.Socket

private const val TAG = "M7AWireless"

enum class WirelessPhase {
    IDLE, DISCOVERING, WAITING_CODE, PAIRING, STARTING, READY, FAILED,
}

/**
 * RemoteInput 在不同 ROM 上把结果放的位置不一样，这里把能拿到的候选都过一遍。
 * 滤掉空格 / 换行后必须是 6 位纯数字，避免把提示文字当码提交。
 */
internal fun normalizePairingCode(vararg candidates: CharSequence?): String =
    candidates.firstNotNullOfOrNull { raw ->
        raw?.toString()?.filter(Char::isDigit)?.takeIf { it.length == 6 }
    }.orEmpty()

/**
 * 通知里只给人话，不再把 Java 异常原文（NoSuchMethodError / 堆栈）贴出来。
 * 原始异常由调用方写进 Log，反馈文本里能查到，排障信息不丢。
 */
internal fun activationFailureMessage(error: Throwable, sdkInt: Int, release: String): String = when (error) {
    is kotlinx.coroutines.TimeoutCancellationException ->
        "等待超时：请确认无线调试仍开着、已连上 Wi-Fi，然后重新点「使用配对码配对设备」"
    is UnsatisfiedLinkError -> "本机缺少配对所需的原生库，请改用 Shizuku 或命令直连"
    is AdbPairingKeyMaterialException ->
        (error.message ?: "系统不支持本机无线调试配对") +
            "。可改用 Shizuku、Root 或电脑 ADB 命令授权"
    else ->
        "激活失败：本机无线调试在这台手机上没能完成（Android $release / API $sdkInt）。" +
            "可重试，或改用 Shizuku、Root、电脑 ADB 命令授权；详细原因已写入反馈日志。"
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

    /**
     * 服务被系统回收、RemoteInput 把它重新拉起时调用：只补 context / shell 和 mDNS，
     * 不重置 phase 与已发现的 pairingPort。之前直接调 start() 会把端口清成 -1，
     * 于是拿着刚输入的码去等一个已经作废的新端口，表现就是「点了没反应」。
     */
    fun resume(context: Context, shell: String) {
        if (isActive()) return
        val saved = _state.value
        start(context, shell)
        _state.value = saved
        Log.i(TAG, "服务恢复，保留已发现端口 ${saved.pairingPort}")
    }

    /** 通知没把码送过来时给一句明确提示，不再静默重发输入框。 */
    fun reportMissingCode() {
        Log.w(TAG, "RemoteInput 没带回来配对码")
        fail("没收到配对码：请点通知上的「填配对码」输入 6 位数字后点右侧发送；若仍不行，回应用里用「兜底输入框」")
    }

    /** 配对码来自常驻通知的 RemoteInput（或应用内兜底输入框）。 */
    fun submitCode(code: String, portHint: Int = -1) {
        val ctx = appContext
        if (ctx == null || code.length != 6 || !code.all(Char::isDigit)) {
            reportMissingCode()
            return
        }
        work?.cancel()
        work = scope.launch {
            try {
                _state.value = _state.value.copy(phase = WirelessPhase.PAIRING, message = "正在配对，请勿关闭无线调试页面…")
                // 通知里带来的 portHint 就是当时系统弹窗的端口，优先直接用，
                // 不再要求它等于当前 mDNS 值（服务恢复时状态可能还没刷回来）。
                Log.i(TAG, "提交配对码，portHint=$portHint，当前端口=${_state.value.pairingPort}")
                val pairingPort = when {
                    portHint > 0 -> portHint
                    _state.value.pairingPort > 0 -> _state.value.pairingPort
                    else -> withTimeout(90_000) { awaitPairingPort() }
                }
                _state.value = _state.value.copy(message = "正在连配对端口 $pairingPort 完成 SPAKE2 配对…")
                val adbKey = key(ctx)
                val ok = AdbPairingClient("127.0.0.1", pairingPort, code, adbKey).use { it.start() }
                if (!ok) {
                    fail("配对失败：系统没有接受这个码。请保持「与设备配对」弹窗开着，重新点一次「使用配对码配对设备」拿新码再试")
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
                fail(activationFailureMessage(error, Build.VERSION.SDK_INT, Build.VERSION.RELEASE))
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
        Log.w(TAG, message)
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
