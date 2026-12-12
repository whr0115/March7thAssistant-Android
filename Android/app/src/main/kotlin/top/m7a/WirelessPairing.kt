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
import java.net.ServerSocket

private const val TAG = "M7AWireless"

private const val READY_MESSAGE = "已就绪：服务由小助手自己启动，可以回首页开始任务"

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
    /** 重新发现期间所有 listening 的 connect 端口，按发现顺序保存。 */
    private val connectCandidates = mutableListOf<Int>()
    /** 前台持流的 ADB 连接：只要它活着，设备端 shell 服务就不会被 adbd 回收。 */
    private var streamClient: AdbClient? = null
    private var streamJob: Job? = null
    /** 当前持流用的 connect 端口，recover() 优先拿它重连。 */
    private var streamPort = -1
    /** READY 之后的低频看门狗：27333 掉了就自愈或重新持流。 */
    private var guardJob: Job? = null
    /** 恢复中标志，避免 guard / 按钮 / ACTION_START 同时开多个 stream。 */
    private var recovering = false
    /** 自动恢复的节流时间戳，避免多个入口反复触发恢复流程。 */
    private var lastRecoverAt = 0L

    fun start(context: Context, shell: String) {
        appContext = context.applicationContext
        // 幂等：无论调用方传原始 adbDirectCommand 还是已转换的命令，落库的一定是前台版本。
        shellCommand = shellFromCommand(shell)
        WirelessLog.attach(context)
        // READY / FAILED 之后回引导页不再另起一段「新一轮」日志，只做恢复，
        // 用户导出的日志里能连着看到设备端断连与恢复的整个经过。
        val currentPhase = _state.value.phase
        if (currentPhase == WirelessPhase.READY || currentPhase == WirelessPhase.FAILED) {
            WirelessLog.log(
                if (currentPhase == WirelessPhase.READY) "state.alreadyReady" else "state.failedReturn",
                "port=$ADB_DIRECT_PORT streamAlive=${streamJob?.isActive == true} streamPort=$streamPort")
            recover()
            return
        }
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
            // 配对后 adbd 会同时广播旧实例和新实例的端口，最后一个解析到的不一定
            // 是已信任公钥的那个。全部记下来，连接时逐个试。
            if (port > 0) synchronized(connectCandidates) {
                connectCandidates.remove(port)
                connectCandidates.add(port)
            }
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
        closeStream()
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
                // v2026.12.21 真机日志：证书重试已经能让 adb.connect.ok、adb.shell.ok，
                // 但设备端日志文件被第一行 `: >` 清空成 0 字节，ps -A 里连
                // sh / app_process / nohup / sleep 都没有，50 秒里 27333 始终不监听。
                // 结论：`&` 起的后台进程组在 adbd 关流时被这台 HONOR 整机清理，
                // setsid / nohup / 写文件都扛不住。改为「前台持流」：shell 服务不返回，
                // 客户端保持 ADB stream 不关，adbd 就不会回收它；输出直接回传。
                var activePort = -1
                var lastError: Throwable? = null
                for (attempt in 1..3) {
                    _state.value = _state.value.copy(connectPort = -1)
                    synchronized(connectCandidates) { connectCandidates.clear() }
                    connectDns?.rediscover()
                    // 给 adbd 写 adb_keys / 重启监听器、并让 mDNS 把新旧端口都播完。
                    delay(1_500)
                    val ports = synchronized(connectCandidates) { connectCandidates.toList().distinct() }
                        .ifEmpty { listOfNotNull(_state.value.connectPort.takeIf { it > 0 }) }
                    WirelessLog.log("connect.candidates", "attempt=$attempt ports=$ports")
                    for (port in ports) {
                        val client = AdbClient(adbKey, port, "127.0.0.1")
                        try {
                            client.connect()
                            if (holdStream(client, port)) {
                                activePort = port
                                break
                            }
                        } catch (error: Throwable) {
                            lastError = error
                            WirelessLog.log("connect.attemptFailed",
                                "attempt=$attempt port=$port certRejected=${isCertificateRejected(error)}", error)
                            runCatching { client.close() }
                        }
                    }
                    if (activePort > 0) break
                    if (attempt < 3) delay(800)
                }
                if (activePort < 0) throw lastError ?: IllegalStateException("无线调试连接端口重试 3 次仍失败")
                WirelessLog.log("connect.port", "port=$activePort streamHeld=true")
                var polls = 0
                withTimeout(60_000) {
                    while (!reachable()) {
                        polls++
                        if (polls % 25 == 0) {
                            WirelessLog.log("service.wait",
                                "polls=$polls ~${polls * 0.4}s streamAlive=${streamJob?.isActive == true}")
                        }
                        delay(400)
                    }
                }
                WirelessLog.log("service.ready", "polls=$polls port=$ADB_DIRECT_PORT")
                _state.value = _state.value.copy(phase = WirelessPhase.READY, message = READY_MESSAGE)
                stopDns()
                startGuard()
            } catch (error: Throwable) {
                closeStream()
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
        // 幂等：无论调用方传原始 adbDirectCommand 还是已转换的命令，落库的一定是前台版本。
        shellCommand = shellFromCommand(shell)
        work?.cancel()
        guardJob?.cancel(); guardJob = null
        recovering = false
        closeStream()
        // 必须先退出 READY，否则 start() 会走 recover 分支而不是重新配对。
        _state.value = WirelessPairingState(
            phase = WirelessPhase.IDLE,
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
        guardJob?.cancel(); guardJob = null
        recovering = false
        closeStream()
        stopDns()
    }

    /** 状态机是否还活着。READY 之后 mDNS 已停，靠持流 Job 判定，不能只看 pairDns。 */
    fun isActive(): Boolean = appContext != null &&
        (pairDns != null || (_state.value.phase == WirelessPhase.READY && streamJob?.isActive == true))

    /**
     * READY 之后任何一次「回到应用」都会调到这里：状态机不重置，只检查持流。
     * 断了就用已知端口重新建 ADB 连接并把前台命令重新跑起来，不需要再配对。
     */
    /** force=true 用于用户手动点「重新检测并授权」；自动来源有 8 秒节流。 */
    fun recover(force: Boolean = false) {
        val ctx = appContext ?: return
        val phase = _state.value.phase
        if (phase != WirelessPhase.READY && phase != WirelessPhase.FAILED) return
        if (reachable() && streamJob?.isActive == true) {
            WirelessLog.log("recover.healthy", "port=$streamPort")
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastRecoverAt < 8_000) {
            WirelessLog.log("recover.throttled", "since=${now - lastRecoverAt}ms")
            return
        }
        if (recovering) {
            WirelessLog.log("recover.inFlight", "")
            return
        }
        lastRecoverAt = now
        recovering = true
        // 持流还在时只是等 while 循环重拉，属于瞬时抖动，不改文案：
        // v25 每次 recover 都把通知/引导页改成「正在恢复连接…」再改回
        // 「已就绪」，一秒一跳，用户看着就像在打架。
        WirelessLog.log("recover.begin",
            "phase=$phase force=$force streamAlive=${streamJob?.isActive == true} reachable=${reachable()} port=$streamPort")
        if (streamJob?.isActive == true) {
            // 持流还在：设备端 while 循环每秒会重拉 app_process。真机日志里
            // service_busy 就是此时又开第二个 stream、两个 app_process 抢 27333。
            // 等它自愈即可，绝不并发新 stream。
            scope.launch {
                try {
                    for (i in 1..8) {
                        delay(1_000)
                        if (reachable()) {
                            WirelessLog.log("recover.selfHealed", "waits=$i")
                            _state.value = _state.value.copy(
                                phase = WirelessPhase.READY, message = READY_MESSAGE)
                            startGuard()
                            return@launch
                        }
                    }
                    WirelessLog.log("recover.waitTimeout", "port=$streamPort")
                    _state.value = _state.value.copy(message = "无线调试正在恢复连接…")
                } finally {
                    recovering = false
                }
            }
            return
        }
        _state.value = _state.value.copy(message = "无线调试正在恢复连接…")
        scope.launch {
            try {
                val adbKey = key(ctx)
                val cached = buildList {
                    if (streamPort > 0) add(streamPort)
                    synchronized(connectCandidates) { addAll(connectCandidates) }
                    val current = _state.value.connectPort
                    if (current > 0) add(current)
                }.distinct()
                WirelessLog.log("recover.ports", "ports=$cached")

                fun tryPorts(list: List<Int>): Boolean {
                    for (port in list) {
                        val client = AdbClient(adbKey, port, "127.0.0.1")
                        try {
                            client.connect()
                            if (holdStream(client, port)) {
                                WirelessLog.log("recover.ok", "port=$port")
                                _state.value = _state.value.copy(
                                    phase = WirelessPhase.READY, connectPort = port,
                                    message = READY_MESSAGE)
                                startGuard()
                                return true
                            }
                        } catch (error: Throwable) {
                            WirelessLog.log("recover.failedPort", "port=$port", error)
                            runCatching { client.close() }
                        }
                    }
                    return false
                }

                if (tryPorts(cached)) return@launch
                // Xiaomi Android 12 真机日志：40781 直接 ECONNREFUSED —— 系统把
                // 无线调试的 TLS 监听也关了。配对关系通常还在，重新发现端口即可，
                // 不用让用户再输一次配对码。
                val discovered = discoverConnectPorts(ctx)
                WirelessLog.log("recover.discovered", "ports=$discovered")
                if (discovered.isNotEmpty() && tryPorts(discovered)) return@launch
                degrade("无线调试端口已关闭，或设备端服务没能重新起来")
            } catch (error: Throwable) {
                WirelessLog.log("recover.error", "", error)
                degrade("恢复连接时出错：${error.javaClass.simpleName}")
            } finally {
                recovering = false
            }
        }
    }

    /** READY 之后的低频看门狗（零连接 bind 探测，无常驻广播）。 */
    private fun startGuard() {
        guardJob?.cancel()
        guardJob = scope.launch {
            var misses = 0
            while (_state.value.phase == WirelessPhase.READY) {
                delay(5_000)
                if (_state.value.phase != WirelessPhase.READY) break
                if (reachable()) { misses = 0; continue }
                misses++
                // 连续 2 次不通才动手，单次波动交给设备端 while 循环自愈。
                if (misses < 2) continue
                WirelessLog.log("guard.degraded",
                    "misses=$misses streamAlive=${streamJob?.isActive == true} port=$streamPort")
                recover()
            }
        }
    }

    /** 缓存端口全失效时，临时重新发现一次 `_adb-tls-connect` 端口。 */
    private suspend fun discoverConnectPorts(ctx: Context): List<Int> {
        val found = mutableListOf<Int>()
        val dns = AdbMdns(ctx, AdbMdns.TLS_CONNECT) { port ->
            if (port > 0) synchronized(found) { if (port !in found) found.add(port) }
        }.also { it.indefinite = true; it.start() }
        try {
            val deadline = System.currentTimeMillis() + 7_000
            while (System.currentTimeMillis() < deadline) {
                val size = synchronized(found) { found.size }
                if (size >= 2) break
                delay(250)
            }
            delay(600)
        } finally {
            runCatching { dns.stop() }
        }
        return synchronized(found) { found.toList() }.distinct()
    }

    /** 恢复不了就明说，不再让状态机停在假 READY、通知还写着「可以回首页」。 */
    private fun degrade(reason: String) {
        WirelessLog.log("state.degraded", reason)
        guardJob?.cancel(); guardJob = null
        closeStream()
        stopDns()
        _state.value = _state.value.copy(
            phase = WirelessPhase.FAILED,
            message = "无线调试连接已断开：$reason。请确认「开发者选项 → 无线调试」仍开着；" +
                "若已关闭，重新打开后回本页点「重新检测并授权」，必要时再输一次配对码。",
        )
    }

    /** 在已连接的 client 上跑前台常驻命令并保持 stream 不关。 */
    private fun holdStream(client: AdbClient, port: Int): Boolean = try {
        val fg = shellFromCommand(shellCommand)
        WirelessLog.log("adb.shell.full", fg.replace(Regex("--token [^ ]+"), "--token ***"))
        // command() 会一直读到 A_CLSE；app_process 常驻就不返回。
        // 这个 client 故意不 close，交给 object 成员持有。
        streamClient = client
        streamPort = port
        streamJob = scope.launch {
            try {
                client.shellCommand(fg) { bytes ->
                    val text = bytes.toString(Charsets.UTF_8).trim().takeLast(1500)
                        .lines().joinToString("\n    ")
                    if (text.isNotBlank()) WirelessLog.log("device.stdout", text)
                }
            } catch (error: Throwable) {
                WirelessLog.log("device.streamEnded", "port=$port", error)
            }
        }
        true
    } catch (error: Throwable) {
        WirelessLog.log("hold.failed", "port=$port", error)
        runCatching { client.close() }
        false
    }

    /**
     * 把 `adb shell "nohup sh -c '…' >/dev/null 2>&1 &"` 改成 ADB shell 前台常驻命令。
     *
     * 真机日志（v2026.12.21 / HONOR ELN2-W09 Android 16）：配对、TLS、shell 下发
     * 全部成功，但日志文件被第一行 `: >` 清空成 0 字节、ps -A 里连 sh / app_process /
     * sleep 都没有，50 秒里 27333 一直不监听。也就是说 `&` 起的后台进程组在 adbd
     * 关闭 stream 时被整机清理，setsid / nohup / 文件重定向都没用。
     *
     * 这里去掉 `&` / nohup / setsid / /dev/null，让 sh 前台跑；输出 `2>&1` 走
     * ADB stream 直接回传，stdin 切 `</dev/null`。客户端保持连接不关，adbd
     * 就不会回收这个 shell 服务，设备端服务因此存活。
     *
     * 只用于「小助手自己走无线调试」这条路径；引导页给用户复制的命令不变。
     * 幂等：resume / 重复调用时已是前台命令就原样返回。
     */
    fun shellFromCommand(command: String): String {
        if (command.contains("</dev/null") && !command.trimEnd().endsWith("&")) return command
        val quote = 34.toChar().toString()
        val backslash = 92.toChar().toString()
        val dollar = 36.toChar().toString()
        val inner = command
            .removePrefix("adb shell " + quote)
            .removeSuffix(quote)
            .replace(backslash + dollar, dollar)
        return inner
            .removePrefix("nohup ")
            .removeSuffix(" &")
            .replace(">/dev/null 2>&1", "2>&1 </dev/null")
    }

    /** 关闭前台持流的 ADB 连接；只在重新配对、主动停止、激活失败时调用。 */
    private fun closeStream() {
        streamJob?.cancel()
        streamJob = null
        runCatching { streamClient?.close() }
        streamClient = null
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

    /**
     * 零连接探测（同 AdbDirectAccess）：不能 Socket.connect() 再 close，
     * 设备端单会话服务会把这次断开当成一轮结束并退出，sleep 1 秒才重拉。
     * 尝试 bind 27333，bind 失败即说明服务在监听。
     */
    private fun reachable(): Boolean = try {
        ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", ADB_DIRECT_PORT), 1) }
        false
    } catch (_: java.io.IOException) {
        true
    }

    private fun stopDns() {
        runCatching { pairDns?.stop() }
        runCatching { connectDns?.stop() }
        pairDns = null; connectDns = null
    }
}
