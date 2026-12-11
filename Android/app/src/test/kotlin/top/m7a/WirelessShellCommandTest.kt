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
    fun runsInForegroundAndKeepsStreamOpen() {
        val out = WirelessPairing.shellFromCommand(command)
        assertFalse("不能再用 & 起后台", out.trimEnd().endsWith("&"))
        assertFalse(out.contains("nohup"))
        assertFalse(out.contains("setsid"))
        assertFalse(out.contains(">/dev/null"))
        assertTrue(out.contains("sh -c"))
        assertTrue(out.contains("app_process"))
        assertTrue(out.contains("--port 27333"))
        assertTrue(out.contains("2>&1"))
        assertTrue(out.contains("</dev/null"))
    }

    @Test
    fun conversionIsIdempotent() {
        val once = WirelessPairing.shellFromCommand(command)
        assertTrue(WirelessPairing.shellFromCommand(once) == once)
    }
}
