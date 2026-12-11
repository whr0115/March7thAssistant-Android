package top.m7a.adb

import android.os.Build
import android.util.Log
import top.m7a.adb.AdbProtocol.ADB_AUTH_RSAPUBLICKEY
import top.m7a.adb.AdbProtocol.ADB_AUTH_SIGNATURE
import top.m7a.adb.AdbProtocol.ADB_AUTH_TOKEN
import top.m7a.adb.AdbProtocol.A_AUTH
import top.m7a.adb.AdbProtocol.A_CLSE
import top.m7a.adb.AdbProtocol.A_CNXN
import top.m7a.adb.AdbProtocol.A_MAXDATA
import top.m7a.adb.AdbProtocol.A_OKAY
import top.m7a.adb.AdbProtocol.A_OPEN
import top.m7a.adb.AdbProtocol.A_STLS
import top.m7a.adb.AdbProtocol.A_STLS_VERSION
import top.m7a.adb.AdbProtocol.A_VERSION
import top.m7a.adb.AdbProtocol.A_WRTE
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket
import top.m7a.WirelessLog

private const val TAG = "AdbClient"
private const val MAX_PAYLOAD = 1024 * 1024

/**
 * 本机无线调试用的最小 ADB host 客户端：只走 TCP（adbd 的 _adb-tls-connect 端口），
 * 不实现 OTG/USB。协议细节与 Zako 的 AdbClient 一致，仅删掉 USB 传输分支。
 */
class AdbClient(private val key: AdbKey, private val port: Int, private val host: String = "127.0.0.1") : Closeable {

    private var socket: Socket? = null
    private lateinit var plainInputStream: DataInputStream
    private lateinit var plainOutputStream: DataOutputStream
    private var useTls = false
    private lateinit var tlsSocket: SSLSocket
    private lateinit var tlsInputStream: DataInputStream
    private lateinit var tlsOutputStream: DataOutputStream

    private val inputStream get() = if (useTls) tlsInputStream else plainInputStream
    private val outputStream get() = if (useTls) tlsOutputStream else plainOutputStream

    fun connect() {
        WirelessLog.log("adb.connect.begin", "host=$host port=$port timeout=5000ms")
        try {
            val sock = Socket().also { this.socket = it }
            sock.connect(InetSocketAddress(host, port), 5000)
            sock.tcpNoDelay = true
            sock.soTimeout = 5000
            plainInputStream = DataInputStream(sock.getInputStream())
            plainOutputStream = DataOutputStream(sock.getOutputStream())

            write(A_CNXN, A_VERSION, A_MAXDATA, "host::")

            var message = read()
            WirelessLog.log("adb.cnxn.reply", "command=0x${message.command.toString(16)} arg0=${message.arg0}")
            if (message.command == A_STLS) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    error("Connect to adb with TLS is not supported before Android 10")
                }
                write(A_STLS, A_STLS_VERSION, 0)
                val sslContext = key.sslContext
                tlsSocket = sslContext.socketFactory.createSocket(sock, host, port, true) as SSLSocket
                tlsSocket.startHandshake()
                Log.d(TAG, "Handshake succeeded.")
                WirelessLog.log("adb.tls.handshake",
                    "cipher=${runCatching { tlsSocket.session.cipherSuite }.getOrDefault("?")}")
                tlsInputStream = DataInputStream(tlsSocket.inputStream)
                tlsOutputStream = DataOutputStream(tlsSocket.outputStream)
                useTls = true
                message = read()
                WirelessLog.log("adb.cnxn.afterTls", "command=0x${message.command.toString(16)}")
            } else if (message.command == A_AUTH) {
                WirelessLog.log("adb.auth", "type=${message.arg0}")
                if (message.arg0 != ADB_AUTH_TOKEN) error("not A_AUTH ADB_AUTH_TOKEN")
                write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(message.data))
                message = read()
                if (message.command != A_CNXN) {
                    write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
                    message = read()
                }
            }
            if (message.command != A_CNXN) error("not A_CNXN")
            sock.soTimeout = 0
            WirelessLog.log("adb.connect.ok", "tls=$useTls port=$port")
        } catch (error: Throwable) {
            WirelessLog.log("adb.connect.failed", "tls=$useTls host=$host port=$port", error)
            throw error
        }
    }

    fun shellCommand(cmd: String, listener: ((ByteArray) -> Unit)? = null) {
        WirelessLog.log("adb.shell.begin", "cmdLen=${cmd.length} head=${cmd.take(160)}")
        try {
            command("shell:$cmd", listener)
            WirelessLog.log("adb.shell.ok", "cmdLen=${cmd.length}")
        } catch (error: Throwable) {
            WirelessLog.log("adb.shell.failed", "cmdLen=${cmd.length}", error)
            throw error
        }
    }

    private var lastLocalId = 0

    fun command(cmd: String, listener: ((ByteArray) -> Unit)? = null) {
        val localId = ++lastLocalId
        write(A_OPEN, localId, 0, cmd)

        var message = read()
        while (message.command in intArrayOf(A_OKAY, A_WRTE, A_CLSE) && message.arg1 != localId) {
            Log.d(TAG, "Ignoring a late packet for stream ${message.arg1}")
            message = read()
        }
        when (message.command) {
            A_OKAY -> {
                val streamId = message.arg0
                while (true) {
                    message = read()
                    if (message.arg1 != localId) continue
                    val remoteId = message.arg0
                    if (message.command == A_WRTE) {
                        if (message.data_length > 0) listener?.invoke(message.data!!)
                        write(A_OKAY, localId, remoteId)
                    } else if (message.command == A_CLSE) {
                        write(A_CLSE, localId, remoteId)
                        break
                    } else {
                        error("not A_WRTE or A_CLSE")
                    }
                }
            }
            A_CLSE -> {
                val remoteId = message.arg0
                write(A_CLSE, localId, remoteId)
            }
            else -> error("not A_OKAY or A_CLSE")
        }
    }

    private fun write(command: Int, arg0: Int, arg1: Int, data: ByteArray? = null) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(command: Int, arg0: Int, arg1: Int, data: String) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(message: AdbMessage) {
        outputStream.write(message.toByteArray())
        outputStream.flush()
        Log.d(TAG, "write ${message.toStringShort()}")
    }

    private fun read(): AdbMessage {
        val header = ByteArray(AdbMessage.HEADER_LENGTH)
        inputStream.readFully(header, 0, header.size)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val dataLength = buffer.int
        val checksum = buffer.int
        val magic = buffer.int
        if (!isHeader(header)) {
            throw IOException("ADB stream out of sync: bad header (command=0x%08X, length=$dataLength)".format(command))
        }
        val data: ByteArray? = if (dataLength >= 0) {
            ByteArray(dataLength).also { inputStream.readFully(it, 0, dataLength) }
        } else null
        val message = AdbMessage(command, arg0, arg1, dataLength, checksum, magic, data)
        message.validateOrThrow()
        Log.d(TAG, "read ${message.toStringShort()}")
        return message
    }

    private fun isHeader(bytes: ByteArray): Boolean {
        if (bytes.size < AdbMessage.HEADER_LENGTH) return false
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.getInt(0)
        val dataLength = buffer.getInt(12)
        return buffer.getInt(20) == command.inv() && dataLength in 0..MAX_PAYLOAD
    }

    override fun close() {
        try { plainInputStream.close() } catch (_: Throwable) {}
        try { plainOutputStream.close() } catch (_: Throwable) {}
        try { socket?.close() } catch (_: Exception) {}
        if (useTls) {
            try { tlsInputStream.close() } catch (_: Throwable) {}
            try { tlsOutputStream.close() } catch (_: Throwable) {}
            try { tlsSocket.close() } catch (_: Exception) {}
        }
    }
}
