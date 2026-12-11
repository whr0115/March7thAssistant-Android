package top.m7a.adb

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import javax.net.ssl.SSLSocket
import top.m7a.WirelessLog

private const val TAG = "AdbPairClient"

/** 系统 TLS 实现拿不到配对密钥材料时抛：文案是可直接展示给用户的人话，不是 Java 堆栈。 */
class AdbPairingKeyMaterialException(message: String) : IllegalStateException(message)

/**
 * 按方法参数类型装配 exportKeyingMaterial 的实参。
 * 不同 AOSP 版本这个方法签名不一致（3 参 / 4 参、int / long、有无 context），
 * 所以不硬编码签名，按类型逐个填。返回 null 表示这个签名我们适配不了。
 * socket 用 Any 是为了能在纯 JVM 单测里覆盖，运行时传的就是 SSLSocket。
 */
internal fun keyingMaterialArgs(
    params: Array<Class<*>>,
    socket: Any,
    label: String,
    context: ByteArray?,
    length: Int,
): Array<Any?>? {
    if (params.isEmpty() || !params[0].isAssignableFrom(socket.javaClass)) return null
    val args = arrayOfNulls<Any>(params.size)
    args[0] = socket
    var hasLabel = false
    var hasLength = false
    for (i in 1 until params.size) {
        args[i] = when (params[i]) {
            String::class.java -> { hasLabel = true; label }
            ByteArray::class.java -> context
            Int::class.java, Int::class.javaObjectType -> { hasLength = true; length }
            Long::class.java, Long::class.javaObjectType -> { hasLength = true; length.toLong() }
            else -> return null
        }
    }
    return if (hasLabel && hasLength) args else null
}

/**
 * SPAKE2 配对要从 TLS 1.3 会话导出 64 字节密钥材料（RFC 5705）。
 * 旧代码编译期直接调 com.android.org.conscrypt.Conscrypt.exportKeyingMaterial，
 * 靠 hidden stub 糊过去；Android 12 的运行库里该类没有这个静态方法，
 * 于是抛 NoSuchMethodError，用户看到「No static method exportKeyingMaterial…」。
 *
 * 改成运行时按名字扫描候选类的同名静态方法：
 *   ① android.net.ssl.SSLSockets（API 30+ 公开 API，不受隐藏 API 限制，优先）
 *   ② com.android.org.conscrypt.Conscrypt（AOSP 内置）
 *   ③ org.conscrypt.Conscrypt（独立 conscrypt）
 * 每个候选都逐个尝试所有同名方法，参数按类型自适应，任何一条成功就用它。
 */
private fun exportKeyingMaterial(
    sslSocket: SSLSocket, label: String, context: ByteArray?, length: Int,
): ByteArray {
    val candidates = listOf(
        "android.net.ssl.SSLSockets",
        "com.android.org.conscrypt.Conscrypt",
        "org.conscrypt.Conscrypt",
    )
    val problems = mutableListOf<String>()
    for (className in candidates) {
        val cls = try {
            Class.forName(className)
        } catch (error: Throwable) {
            problems += "$className: 类不可用(${error.javaClass.simpleName})"
            continue
        }
        WirelessLog.log("pair.keymaterial.class", className)
        val methods = try {
            cls.declaredMethods.filter { it.name == "exportKeyingMaterial" && Modifier.isStatic(it.modifiers) }
        } catch (error: Throwable) {
            problems += "$className: 枚举方法失败(${error.javaClass.simpleName})"
            emptyList()
        }
        for (method: Method in methods) {
            val args = keyingMaterialArgs(method.parameterTypes, sslSocket, label, context, length)
                ?: continue
            val result = try {
                method.isAccessible = true
                method.invoke(null, *args) as? ByteArray
            } catch (error: Throwable) {
                problems += "$className#${method.name}: ${error.javaClass.simpleName}"
                null
            }
            if (result != null && result.size >= length) {
                Log.d(TAG, "密钥材料导出成功：$className (${method.parameterTypes.joinToString { it.simpleName }})")
                WirelessLog.log("pair.keymaterial.ok", "$className args=${method.parameterTypes.joinToString { it.simpleName }}")
                return result.copyOf(length)
            }
        }
    }
    Log.w(TAG, "所有 exportKeyingMaterial 候选均失败：${problems.joinToString("; ")}")
    WirelessLog.log("pair.keymaterial.failed", problems.joinToString("; "))
    throw AdbPairingKeyMaterialException(
        "这台手机的系统 TLS 实现不支持导出无线调试配对密钥" +
            "（Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}）。" +
            "本机无线调试在此系统上不可用，请改用 Shizuku、Root 或电脑 ADB 命令授权。",
    )
}

private const val kCurrentKeyHeaderVersion = 1.toByte()
private const val kMinSupportedKeyHeaderVersion = 1.toByte()
private const val kMaxSupportedKeyHeaderVersion = 1.toByte()
private const val kMaxPeerInfoSize = 8192
private const val kMaxPayloadSize = kMaxPeerInfoSize * 2

private const val kExportedKeyLabel = "adb-label\u0000"
private const val kExportedKeySize = 64

private const val kPairingPacketHeaderSize = 6

private class PeerInfo(
        val type: Byte,
        data: ByteArray) {

    val data = ByteArray(kMaxPeerInfoSize - 1)

    init {
        data.copyInto(this.data, 0, 0, data.size.coerceAtMost(kMaxPeerInfoSize - 1))
    }

    enum class Type(val value: Byte) {
        ADB_RSA_PUB_KEY(0.toByte()),
        ADB_DEVICE_GUID(0.toByte()),
    }

    fun writeTo(buffer: ByteBuffer) {
        buffer.run {
            put(type)
            put(data)
        }

        Log.d(TAG, "write PeerInfo ${toStringShort()}")
    }

    override fun toString(): String {
        return "PeerInfo(${toStringShort()})"
    }

    fun toStringShort(): String {
        return "type=$type, data=${data.contentToString()}"
    }

    companion object {

        fun readFrom(buffer: ByteBuffer): PeerInfo {
            val type = buffer.get()
            val data = ByteArray(kMaxPeerInfoSize - 1)
            buffer.get(data)
            return PeerInfo(type, data)
        }
    }
}

private class PairingPacketHeader(
        val version: Byte,
        val type: Byte,
        val payload: Int) {

    enum class Type(val value: Byte) {
        SPAKE2_MSG(0.toByte()),
        PEER_INFO(1.toByte())
    }

    fun writeTo(buffer: ByteBuffer) {
        buffer.run {
            put(version)
            put(type)
            putInt(payload)
        }

        Log.d(TAG, "write PairingPacketHeader ${toStringShort()}")
    }

    override fun toString(): String {
        return "PairingPacketHeader(${toStringShort()})"
    }

    fun toStringShort(): String {
        return "version=${version.toInt()}, type=${type.toInt()}, payload=$payload"
    }

    companion object {

        fun readFrom(buffer: ByteBuffer): PairingPacketHeader? {
            val version = buffer.get()
            val type = buffer.get()
            val payload = buffer.int

            if (version < kMinSupportedKeyHeaderVersion || version > kMaxSupportedKeyHeaderVersion) {
                Log.e(TAG, "PairingPacketHeader version mismatch (us=$kCurrentKeyHeaderVersion them=${version})")
                return null
            }
            if (type != Type.SPAKE2_MSG.value && type != Type.PEER_INFO.value) {
                Log.e(TAG, "Unknown PairingPacket type=${type}")
                return null
            }
            if (payload <= 0 || payload > kMaxPayloadSize) {
                Log.e(TAG, "header payload not within a safe payload size (size=${payload})")
                return null
            }

            val header = PairingPacketHeader(version, type, payload)
            Log.d(TAG, "read PairingPacketHeader ${header.toStringShort()}")
            return header
        }
    }
}

private class PairingContext private constructor(private val nativePtr: Long) {

    val msg: ByteArray

    init {
        msg = nativeMsg(nativePtr)
    }

    fun initCipher(theirMsg: ByteArray) = nativeInitCipher(nativePtr, theirMsg)

    fun encrypt(`in`: ByteArray) = nativeEncrypt(nativePtr, `in`)

    fun decrypt(`in`: ByteArray) = nativeDecrypt(nativePtr, `in`)

    fun destroy() = nativeDestroy(nativePtr)

    private external fun nativeMsg(nativePtr: Long): ByteArray

    private external fun nativeInitCipher(nativePtr: Long, theirMsg: ByteArray): Boolean

    private external fun nativeEncrypt(nativePtr: Long, inbuf: ByteArray): ByteArray?

    private external fun nativeDecrypt(nativePtr: Long, inbuf: ByteArray): ByteArray?

    private external fun nativeDestroy(nativePtr: Long)

    companion object {

        fun create(password: ByteArray): PairingContext? {
            val nativePtr = nativeConstructor(true, password)
            return if (nativePtr != 0L) PairingContext(nativePtr) else null
        }

        @JvmStatic
        private external fun nativeConstructor(isClient: Boolean, password: ByteArray): Long
    }
}

@RequiresApi(Build.VERSION_CODES.R)
class AdbPairingClient(private val host: String, private val port: Int, private val pairCode: String, private val key: AdbKey) : Closeable {

    private enum class State {
        Ready,
        ExchangingMsgs,
        ExchangingPeerInfo,
        Stopped
    }

    private lateinit var socket: Socket
    private lateinit var inputStream: DataInputStream
    private lateinit var outputStream: DataOutputStream

    private val peerInfo: PeerInfo = PeerInfo(PeerInfo.Type.ADB_RSA_PUB_KEY.value, key.adbPublicKey)
    private lateinit var pairingContext: PairingContext
    private var state: State = State.Ready

    fun start(): Boolean {
        WirelessLog.log("pair.start", "host=$host port=$port")
        return try {
            setupTlsConnection()
            WirelessLog.log("pair.tls.ready", "port=$port")

            state = State.ExchangingMsgs
            if (!doExchangeMsgs()) {
                WirelessLog.log("pair.spake2.failed", "port=$port")
                state = State.Stopped
                return false
            }
            WirelessLog.log("pair.spake2.ok", "port=$port")

            state = State.ExchangingPeerInfo
            if (!doExchangePeerInfo()) {
                WirelessLog.log("pair.peerinfo.failed", "port=$port")
                state = State.Stopped
                return false
            }
            WirelessLog.log("pair.peerinfo.ok", "port=$port")

            state = State.Stopped
            WirelessLog.log("pair.done", "port=$port ok=true")
            true
        } catch (error: Throwable) {
            WirelessLog.log("pair.exception", "state=$state host=$host port=$port", error)
            throw error
        }
    }

    private fun setupTlsConnection() {
        // 旧代码 Socket(host, port) 没设超时：TLS 握手一挂，通知永远停在「正在配对」，
        // 系统自然也不会记下已配对设备。连接 5 秒、读写 15 秒，超时就明确报错。
        WirelessLog.log("pair.tls.connect", "host=$host port=$port timeout=5000ms")
        socket = Socket()
        socket.connect(InetSocketAddress(host, port), 5_000)
        socket.soTimeout = 15_000
        socket.tcpNoDelay = true

        val sslContext = key.sslContext
        val sslSocket = sslContext.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        sslSocket.startHandshake()
        Log.d(TAG, "Handshake succeeded.")
        WirelessLog.log("pair.tls.handshake", "cipher=${runCatching { sslSocket.session.cipherSuite }.getOrDefault("?")}")

        inputStream = DataInputStream(sslSocket.inputStream)
        outputStream = DataOutputStream(sslSocket.outputStream)

        val pairCodeBytes = pairCode.toByteArray()
        val keyMaterial = exportKeyingMaterial(sslSocket, kExportedKeyLabel, null, kExportedKeySize)
        val passwordBytes = ByteArray(pairCode.length + keyMaterial.size)
        pairCodeBytes.copyInto(passwordBytes)
        keyMaterial.copyInto(passwordBytes, pairCodeBytes.size)

        val pairingContext = PairingContext.create(passwordBytes)
        checkNotNull(pairingContext) { "Unable to create PairingContext." }
        this.pairingContext = pairingContext
        WirelessLog.log("pair.context", "passwordLen=${passwordBytes.size} keyMaterialLen=${keyMaterial.size}")
    }

    private fun createHeader(type: PairingPacketHeader.Type, payloadSize: Int): PairingPacketHeader {
        return PairingPacketHeader(kCurrentKeyHeaderVersion, type.value, payloadSize)
    }

    private fun readHeader(): PairingPacketHeader? {
        val bytes = ByteArray(kPairingPacketHeaderSize)
        inputStream.readFully(bytes)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return PairingPacketHeader.readFrom(buffer)
    }

    private fun writeHeader(header: PairingPacketHeader, payload: ByteArray) {
        val buffer = ByteBuffer.allocate(kPairingPacketHeaderSize).order(ByteOrder.BIG_ENDIAN)
        header.writeTo(buffer)

        outputStream.write(buffer.array())
        outputStream.write(payload)
        Log.d(TAG, "write payload, size=${payload.size}")
    }

    private fun doExchangeMsgs(): Boolean {
        val msg = pairingContext.msg
        val size = msg.size

        val ourHeader = createHeader(PairingPacketHeader.Type.SPAKE2_MSG, size)
        writeHeader(ourHeader, msg)

        val theirHeader = readHeader() ?: return false
        if (theirHeader.type != PairingPacketHeader.Type.SPAKE2_MSG.value) return false

        val theirMessage = ByteArray(theirHeader.payload)
        inputStream.readFully(theirMessage)

        return pairingContext.initCipher(theirMessage)
    }

    private fun doExchangePeerInfo(): Boolean {
        val buf = ByteBuffer.allocate(kMaxPeerInfoSize).order(ByteOrder.BIG_ENDIAN)
        peerInfo.writeTo(buf)

        val outbuf = pairingContext.encrypt(buf.array()) ?: return false

        val ourHeader = createHeader(PairingPacketHeader.Type.PEER_INFO, outbuf.size)
        writeHeader(ourHeader, outbuf)

        val theirHeader = readHeader() ?: return false
        if (theirHeader.type != PairingPacketHeader.Type.PEER_INFO.value) return false

        val theirMessage = ByteArray(theirHeader.payload)
        inputStream.readFully(theirMessage)

        val decrypted = pairingContext.decrypt(theirMessage) ?: throw AdbInvalidPairingCodeException()
        if (decrypted.size != kMaxPeerInfoSize) {
            Log.e(TAG, "Got size=${decrypted.size} PeerInfo.size=$kMaxPeerInfoSize")
            return false
        }
        val theirPeerInfo = PeerInfo.readFrom(ByteBuffer.wrap(decrypted))
        Log.d(TAG, theirPeerInfo.toString())
        return true
    }

    override fun close() {
        // 握手失败时这几个 lateinit 可能还没赋值，不能无条件访问，否则把真实异常盖掉。
        if (::inputStream.isInitialized) runCatching { inputStream.close() }
        if (::outputStream.isInitialized) runCatching { outputStream.close() }
        if (::socket.isInitialized) runCatching { socket.close() }
        if (::pairingContext.isInitialized && state != State.Ready) {
            runCatching { pairingContext.destroy() }
        }
    }

    companion object {

        init {
            System.loadLibrary("adb")
        }

        @JvmStatic
        external fun available(): Boolean
    }
}
