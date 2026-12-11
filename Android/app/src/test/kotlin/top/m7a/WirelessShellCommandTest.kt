package top.m7a

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessShellCommandTest {

    // 用 Char(92) 拼出字面 \$，避免 Kotlin 字符串模板把 $APK 当成表达式。
    private val dollar = "${'$'}"
    private val escaped = Char(92).toString() + dollar

    private val command =
        "adb shell \"nohup sh -c 'APK=${escaped}(pm path top.m7a | cut -d: -f2); " +
            "while :; do CLASSPATH=${escaped}APK app_process /system/bin " +
            "org.march7th.deviceservice.AppServer ${escaped}APK --direct --token 0123456789abcdef " +
            "--port 27333; sleep 1; done' >/dev/null 2>&1 &\""

    @Test
    fun stripsAdbShellWrapperAndRestoresDollars() {
        val out = WirelessPairing.shellFromCommand(command)
        assertFalse(out.startsWith("adb shell"))
        assertFalse(out.contains(escaped + "APK"))
        assertTrue(out.contains(dollar + "(pm path top.m7a"))
    }

    @Test
    fun detachesFromAdbSessionAndKeepsDeviceOutput() {
        val out = WirelessPairing.shellFromCommand(command)
        assertTrue(out.startsWith(": > $WIRELESS_DEVICE_LOG"))
        assertTrue(out.contains("command -v setsid"))
        assertTrue(out.contains(">> $WIRELESS_DEVICE_LOG 2>&1"))
        assertFalse(out.contains("done' >/dev/null"))
    }
}
