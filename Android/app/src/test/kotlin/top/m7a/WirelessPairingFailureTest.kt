package top.m7a

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.net.ssl.SSLProtocolException
import top.m7a.adb.AdbPairingKeyMaterialException

class WirelessPairingFailureTest {

    private val rawHiddenApiError =
        "No static method exportKeyingMaterial(Ljavax/net/ssl/SSLSocket;Ljava/lang/String;[BI)[B " +
            "in class Lcom/android/org/conscrypt/Conscrypt; or its super classes"

    @Test
    fun hiddenApiErrorIsTranslatedToReadableChinese() {
        val message = activationFailureMessage(NoSuchMethodError(rawHiddenApiError), 31, "12")
        assertFalse(message.contains("No static method"))
        assertFalse(message.contains("Conscrypt"))
        assertTrue(message.contains("Android 12 / API 31"))
        assertTrue(message.contains("反馈日志"))
        assertTrue(message.contains("Shizuku"))
    }

    @Test
    fun keyMaterialExceptionKeepsItsOwnGuidance() {
        val own = "这台手机的系统 TLS 实现不支持导出无线调试配对密钥（Android 12 / API 31）。"
        val message = activationFailureMessage(AdbPairingKeyMaterialException(own), 31, "12")
        assertTrue(message.contains("系统 TLS 实现不支持"))
        assertTrue(message.contains("Shizuku"))
        assertFalse(message.contains("No static method"))
    }

    @Test
    fun unsatisfiedLinkErrorKeepsItsOwnGuidance() {
        assertTrue(activationFailureMessage(UnsatisfiedLinkError("libadb.so"), 31, "12").contains("原生库"))
    }

    @Test
    fun certificateRejectedExplainsStaleConnectPort() {
        val error = SSLProtocolException(
            "Read error: SSLV3_ALERT_CERTIFICATE_UNKNOWN (external/boringssl/src/ssl/tls_record.cc)",
        )
        val message = activationFailureMessage(error, 36, "16")
        assertTrue(message.contains("配对成功"))
        assertTrue(message.contains("证书"))
        assertTrue(message.contains("Android 16 / API 36"))
        assertTrue(message.contains("Shizuku"))
        assertFalse(message.contains("CERTIFICATE_UNKNOWN"))
    }

    @Test
    fun certificateDetectionWalksCauseChain() {
        assertTrue(isCertificateRejected(RuntimeException("wrapper", SSLProtocolException("certificate_unknown"))))
        assertFalse(isCertificateRejected(RuntimeException("Connection refused")))
    }

    @Test
    fun ordinaryRuntimeExceptionDoesNotLeakItsRawMessage() {
        val message = activationFailureMessage(RuntimeException("Connection refused / 连接被拒绝"), 31, "12")
        assertFalse(message.contains("Connection refused"))
        assertTrue(message.contains("反馈日志"))
    }
}
