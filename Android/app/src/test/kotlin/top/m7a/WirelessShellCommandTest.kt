package top.m7a

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessShellCommandTest {

    private val command =
        "adb shell \"nohup sh -c 'APK=\\$(pm path top.m7a | cut -d: -f2); " +
            "while :; do CLASSPATH=\\$APK app_process /system/bin " +
            "org.march7th.deviceservice.AppServer \\$APK --direct --token 0123456789abcdef " +
            "--port 27333; sleep 1; done' >/dev/null 2>&1 &\""

    @Test
    fun stripsAdbShellWrapperAndRestoresDollars() {
        val out = WirelessPairing.shellFromCommand(command)
        assertFalse(out.startsWith("adb shell"))
        assertFalse(out.contains("\\\$APK"))
        assertTrue(out.contains("\$(pm path top.m7a"))
    }

    @Test
    fun detachesFromAdbSessionAndKeepsDeviceOutput() {
        val out = WirelessPairing.shellFromCommand(command)
        assertTrue(out.startsWith(": > $WIRELESS_DEVICE_LOG"))
        assertTrue(out.contains("command -v setsid"))
        assertTrue(out.contains(">> $WIRELESS_DEVICE_LOG 2>&1"))
        // 原来的 /dev/null 重定向已被换成可回读的日志文件
        assertFalse(out.contains("done' >/dev/null"))
    }
}
