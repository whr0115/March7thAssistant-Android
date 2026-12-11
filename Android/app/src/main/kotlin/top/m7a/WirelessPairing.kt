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

/** 设备端 app_process 的输出落在这里（shell uid 可写），启动后由 App 回读进独立日志。 */
internal const val WIRELESS_DEVICE_LOG = "/data/local/tmp/m7a-deviceservice.log"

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
/**
 * adbd 在 TLS 握手时不信任客户端证书：alert 文本藏在 SSLProtocolException.message 里，
 * 也可能被包一层 RuntimeException，沿 cause 链找一遍。
 */
internal fun isCertificateRejected(error: Throwable): Boolean {
    var current: Throwable? = error
    while (current != null) {
        val text = current.message.orEmpty()
        if (text.contains("CERTIFICATE_UNKNOWN", ignoreCase = true) ||
            text.contains("certificate_unknown", ignoreCase = true)
        ) return true
        current = current.cause
    }
    return false
}

internal fun activationFailureMessage(error: Throwable, sdkInt: Int, release: String): String = when (error) {
    is kotlinx.coroutines.TimeoutCancellationException ->
        "等待超时：请确认无线调试仍开着、已连上 Wi-Fi，然后重新点「使用配对码配对设备」"
    is UnsatisfiedLinkError -> "本机缺少配对所需的原生库，请改用 Shizuku 或命令直连"
    is AdbPairingKeyMaterialException ->
        (error.message ?: "系统不支持本机无线调试配对") +
            "。可改用 Shizuku、Root 或电脑 ADB 命令授权"
    else -> if (isCertificateRejected(error)) {
        "配对成功，但系统无线调试拒绝了这次连接（客户端证书还没被信任）：配对后连接端口会刷新，" +
            "已自动重新找端口重试 3 次。仍失败请关掉「无线调试」再打开、重新点「使用配对码配对设备」拿新码；" +
            "也可改用 Shizuku、Root 或电脑 ADB 命令授权（Android $release / API $sdkInt）。"
    } else {
        "激活失败：本机无线调试在这台手机上没能完成（Android $release / API $sdkInt）。" +
            "可重试，或改用 Shizuku、Root、电脑 ADB 命令授权；详细原因已写入反馈日志。"
    }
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
        WirelessLog.attach(context)
        WirelessLog.begin(context)
        val before = _state.value
        WirelessLog.log("state.start",
            "sdk=${Build.VERSION.SDK_INT} shellLen=${shell.length} before=${before.phase}/${before.pairingPort}/${before.connectPort}")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            _state.value = WirelessPairingState(
                phase = WirelessPhase.FAILED,
                message = "当前系统低于 Android 11，没有无线调试。请改用 Shizuku 或最底部的命令直连。",
            )
            WirelessLog.log("state.unsupported", "sdk=${Build.VERSION.SDK_INT}")
            return
        }
        if (_state.value.phase == WirelessPhase.READY && reachable()) {
            WirelessLog.log("state.alreadyReady", "port=$ADB_DIRECT_PORT")
            return
        }
        stopDns()
        _state.value = WirelessPairingState(phase = WirelessPhase.DISCOVERING, message = "正在寻找无线调试的配对端口…")
        val ctx = appContext ?: return
        pairDns = AdbMdns(ctx, AdbMdns.TLS_PAIRING) { port ->
            val phase = _state.value.phase
            WirelessLog.log("mdns.pairing", "port=$port phase=$phase")
            // 配对码弹窗收起时端口会消失。正在配对 / 启动设备端服务时不能把进度文案
            // 覆盖成「端口已消失」，否则用户会看到「正在配对并连接」配着这句失败提示。
            val waiting = phase in setOf(
                WirelessPhase.IDLE, WirelessPhase.DISCOVERING,
                WirelessPhase.WAITING_CODE, WirelessPhase.FAILED)
            if (waiting) {
                _state.value = _state.value.copy(
                    pairingPort = port,
                    message = if (port > 0) "已找到配对端口 $port，请在通知栏里输入系统显示的 6 位配对码"
                              else "配对端口已消失，请重新点「使用配对码配对设备」",
                )
                // 失败后只要弹窗还开着（端口还在），就允许在通知里直接重输，别把用户赶回系统页。
                if (port > 0 && phase in setOf(
                        WirelessPhase.DISCOVERING, WirelessPhase.WAITING_CODE, WirelessPhase.FAILED)) {
                    _state.value = _state.value.copy(phase = WirelessPhase.WAITING_CODE,
                        message = "已找到配对端口 $port，请在通知栏里输入系统显示的 6 位配对码")
                }
            } else {
                _state.value = _state.value.copy(pairingPort = port)
            }
        }.also { it.indefinite = true; it.start() }
        connectDns = AdbMdns(ctx, AdbMdns.TLS_CONNECT) { port ->
            WirelessLog.log("mdns.connect", "port=$port phase=${_state.value.phase}")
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
        WirelessLog.log("state.resume", "phase=${saved.phase} pairingPort=${saved.pairingPort} connectPort=${saved.connectPort}")
    }

    /** 通知没把码送过来时给一句明确提示，不再静默重发输入框。 */
    fun reportMissingCode() {
        Log.w(TAG, "RemoteInput 没带回来配对码")
        WirelessLog.log("code.missing", "phase=${_state.value.phase} pairingPort=${_state.value.pairingPort}")
        fail("没收到配对码：请点通知上的「填配对码」输入 6 位数字后点右侧发送；若仍不行，回应用里用「兜底输入框」")
    }

    /** 配对码来自常驻通知的 RemoteInput（或应用内兜底输入框）。 */
    fun submitCode(code: String, portHint: Int = -1) {
        val ctx = appContext
        if (ctx == null || code.length != 6 || !code.all(Char::isDigit)) {
            WirelessLog.log("code.rejected", "len=${code.length} hasContext=${ctx != null}")
            reportMissingCode()
            return
        }
        WirelessLog.log("code.submit",
            "codeLen=6 portHint=$portHint pairingPort=${_state.value.pairingPort} phase=${_state.value.phase}")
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
                WirelessLog.log("pair.begin", "host=127.0.0.1 port=$pairingPort")
                _state.value = _state.value.copy(message = "正在连配对端口 $pairingPort 完成 SPAKE2 配对…")
                val adbKey = key(ctx)
                val ok = AdbPairingClient("127.0.0.1", pairingPort, code, adbKey).use { it.start() }
                WirelessLog.log("pair.result", "ok=$ok port=$pairingPort")
                if (!ok) {
                    fail("配对失败：系统没有接受这个码。请保持「与设备配对」弹窗开着，重新点一次「使用配对码配对设备」拿新码再试")
                    return@launch
                }
                _state.value = _state.value.copy(phase = WirelessPhase.STARTING, message = "配对成功，正在启动设备端服务…")
                WirelessLog.log("adb.key", "sha256=${adbKey.certificateFingerprint().take(16)}")
                // 真机日志（v2026.12.20 / HONOR Android 16）：pair.done ok=true 之后，
                // 连配对前缓存的 33073 端口时 adbd 回 SSLV3_ALERT_CERTIFICATE_UNKNOWN。
                // 原因是配对成功会把公钥写进 adb_keys 并重启 TLS 监听端口，旧端口上的
                // 实例还没信任新公钥；而 mDNS 已 accepted=true 不再播报新端口。
                // 这里每轮强制重新发现端口 + 最多 3 次，绝不再复用旧端口。
                var activePort = -1
                var lastError: Throwable? = null
                for (attempt in 1..3) {
                    _state.value = _state.value.copy(connectPort = -1)
                    connectDns?.rediscover()
                    // 给 adbd 写 adb_keys / 重启监听器的时间。
                    delay(1_200)
                    val port = withTimeout(30_000) { awaitConnectPort() }
                    WirelessLog.log("connect.attempt", "attempt=$attempt port=$port")
                    try {
                        WirelessLog.log("adb.shell.full",
                            shellCommand.replace(Regex("--token [^ ]+"), "--token ***"))
                        AdbClient(adbKey, port, "127.0.0.1").use { client ->
                            client.connect()
                            client.shellCommand(shellCommand)
                            // 给 app_process 一点启动时间，再把它的 stdout/stderr 抓回来。
                            delay(2_000)
                            readDeviceLog(client, "device.log.afterStart")
                        }
                        activePort = port
                        break
                    } catch (error: Throwable) {
                        lastError = error
                        WirelessLog.log("connect.attemptFailed",
                            "attempt=$attempt port=$port certRejected=${isCertificateRejected(error)}", error)
                        if (attempt < 3) delay(800)
                    }
                }
                if (activePort < 0) throw lastError ?: IllegalStateException("无线调试连接端口重试 3 次仍失败")
                WirelessLog.log("connect.port", "port=$activePort connected")
                var polls = 0
                withTimeout(60_000) {
                    while (!reachable()) {
                        polls++
                        if (polls % 25 == 0) {
                            WirelessLog.log("service.wait", "polls=$polls ~${polls * 0.4}s")
                            // 每 10 秒再读一次：能看出 app_process 是在反复秒退、还是根本没被拉起。
                            runCatching {
                                AdbClient(adbKey, activePort, "127.0.0.1").use { probe ->
                                    probe.connect()
                                    readDeviceLog(probe, "device.log.wait")
                                }
                            }.onFailure { WirelessLog.log("device.log.waitFailed", "", it) }
                        }
                        delay(400)
                    }
                }
                WirelessLog.log("service.ready", "polls=$polls port=$ADB_DIRECT_PORT")
                _state.value = _state.value.copy(phase = WirelessPhase.READY, message = "已就绪：服务由小助手自己启动，可以回首页开始任务")
                stopDns()
            } catch (error: Throwable) {
                Log.w(TAG, "本机无线调试激活失败", error)
                WirelessLog.log("activation.failed",
                    "phase=${_state.value.phase} pairingPort=${_state.value.pairingPort} connectPort=${_state.value.connectPort}", error)
                fail(activationFailureMessage(error, Build.VERSION.SDK_INT, Build.VERSION.RELEASE))
            }
        }
    }

    /** 重新发现端口（通知里的「重试」/ 应用内兜底输入框都会用）。 */
    fun restart(context: Context, shell: String) {
        WirelessLog.log("state.restart", "phase=${_state.value.phase}")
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
        WirelessLog.log("state.stop", "phase=${_state.value.phase}")
        work?.cancel(); work = null
        stopDns()
    }

    /** 前台服务判断状态机是否还活着（进程回收后会被 RemoteInput 重新拉起）。 */
    fun isActive(): Boolean = appContext != null && pairDns != null

    /**
     * adbDirectCommand 外面包了一层 "adb shell \"…\""，这里剥壳给 adbd 的 sh -c 用。
     *
     * 真机日志（v2026.12.18）显示：SPAKE2、TLS、ADB CNXN、shell 下发全成功，
     * 但 27333 端口 50 秒都没起来。原因是 `nohup … &` 起的后台进程仍留在
     * ADB shell 的会话/进程组里，adbd 一关流就把它一起清掉；而且输出全丢进
     * /dev/null，连 app_process 报什么都看不到。
     *
     * 这里只加固「小助手自己走无线调试」这一条路径，不动引导页给用户复制的命令：
     *  · setsid（存在时）让进程脱离会话；
     *  · 输出改写到可读文件，启动后回读进无线调试独立日志；
     *  · 每轮先清空该文件，避免读到上一次的旧报错。
     */
    fun shellFromCommand(command: String): String {
        val quote = 34.toChar().toString()
        val backslash = 92.toChar().toString()
        val dollar = 36.toChar().toString()
        val inner = command
            .removePrefix("adb shell " + quote)
            .removeSuffix(quote)
            .replace(backslash + dollar, dollar)
        // 外层重定向必须保持 /dev/null：v19 把它改成写 /data/local/tmp，在部分
        // Android 16 / 厂商 SELinux 设备上该文件不可写，重定向失败会让整条后台命令
        // 根本不执行（日志里就是「文件为空 + 27333 不监听」）。日志改到 sh -c 内部做并容错。
        val withInnerLog = inner.replace(
            "nohup sh -c '",
            "nohup sh -c 'LOG=$WIRELESS_DEVICE_LOG; " +
                "if : > \"\$LOG\" 2>/dev/null; then exec >>\"\$LOG\" 2>&1; " +
                "else exec >/dev/null 2>&1; fi; ",
        )
        val s = "\$S"
        return ": > $WIRELESS_DEVICE_LOG 2>/dev/null; " +
            "if command -v setsid >/dev/null 2>&1; then S=setsid; else S=; fi; " +
            "$s $withInnerLog"
    }

    /** 通过同一个 ADB 连接把设备端日志读回来，续行缩进 4 空格，保持一行一步的格式。 */
    private fun readDeviceLog(client: AdbClient, tag: String) {
        runCatching {
            val out = StringBuilder()
            // 带 2>&1：文件不存在 / 权限拒绝时能看到真实报错，v19 被 /dev/null 吞成了「空」。
            client.shellCommand("tail -c 4096 $WIRELESS_DEVICE_LOG 2>&1") { bytes ->
                if (out.length < 8192) out.append(bytes.toString(Charsets.UTF_8))
            }
            val text = out.toString().takeLast(4000).trim()
                .ifBlank { "（设备端日志为空：app_process 没有输出）" }
                .lines().joinToString("\n    ")
            WirelessLog.log(tag, text)
            // 再加一组环境诊断，区分「命令根本没执行」「app_process 秒退」「起来了但没监听」。
            val pkg = appContext?.packageName ?: "top.m7a"
            val diag = StringBuilder()
            client.shellCommand(
                "echo ===FILE===; ls -l $WIRELESS_DEVICE_LOG 2>&1; " +
                    "echo ===PROC===; ps -A 2>&1 | grep -E 'app_process|m7a'; " +
                    "echo ===APK===; pm path $pkg 2>&1; " +
                    "echo ===SELINUX===; getenforce 2>&1",
            ) { bytes -> if (diag.length < 8192) diag.append(bytes.toString(Charsets.UTF_8)) }
            WirelessLog.log(
                "$tag.diag",
                diag.toString().trim().takeLast(3000)
                    .ifBlank { "（诊断命令无输出）" }
                    .lines().joinToString("\n    "),
            )
        }.onFailure { WirelessLog.log("$tag.failed", "", it) }
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        WirelessLog.log("state.failed", message.take(300))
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
