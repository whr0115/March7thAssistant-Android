package top.m7a

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 望月全套能力与米游社自动化的集成契约，防止后续改动悄悄丢掉其中一块。 */
class MiyousheIntegrationTest {
    private fun read(path: String) = File(path).takeIf(File::isFile)?.readText() ?: ""

    private val app = "src/main"
    private val root = "../.."

    @Test
    fun versionIsBumpedToMajorRelease() {
        assertEquals("v2027.1.0", read("$root/assets/config/version.txt").trim())
    }

    @Test
    fun moongazerJavaSourcesAreAllPresent() {
        val names = listOf(
            "MoongazerActivity", "RecordSyncActivity", "DownloadReceiver", "Inbox", "MgLog",
            "ShizukuShell", "HoyoConfig", "HoyoCookie", "HoyoAutoConfig", "HoyoGachaFetch", "HoyoRecordSync",
        )
        for (name in names) {
            assertTrue("$name 没搬进来", read("$app/java/com/example/moongazer/$name.java").contains("package com.example.moongazer"))
        }
    }

    @Test
    fun webAssetsArePackagedUnderMoongazer() {
        for (name in listOf("index.html", "app.js", "core.js", "styles.css", "sw.js", "manifest.webmanifest")) {
            assertTrue("$name 没搬进来", File("$app/assets/moongazer/$name").isFile)
        }
        // 网页壳按新路径加载，且 WebView 的 JS 桥名不变。
        val activity = read("$app/java/com/example/moongazer/MoongazerActivity.java")
        assertTrue(activity.contains("file:///android_asset/moongazer/index.html"))
        assertTrue(activity.contains("addJavascriptInterface(new Bridge(), \"MgBridge\")"))
    }

    @Test
    fun manifestRegistersEveryEntry() {
        val manifest = read("$app/AndroidManifest.xml")
        assertTrue(manifest.contains("com.example.moongazer.MoongazerActivity"))
        assertTrue(manifest.contains("com.example.moongazer.RecordSyncActivity"))
        assertTrue(manifest.contains("com.example.moongazer.DownloadReceiver"))
        assertTrue(manifest.contains("com.mihoyo.hyperion"))
        assertTrue(manifest.contains("android.permission.ACCESS_DOWNLOAD_MANAGER"))
    }

    @Test
    fun pythonAutomationUsesVirtualDisplayAndTextMatching() {
        val script = read("$app/python/miyoushe_task.py")
        assertTrue(script.contains("WIDTH, HEIGHT, DPI = 720, 1600, 320"))
        assertTrue(script.contains("PACKAGE = \"com.mihoyo.hyperion\""))
        assertTrue(script.contains("create_display"))
        assertTrue(script.contains("recognize_multi_lines"))
        assertTrue(script.contains("签到福利"))
        assertTrue(script.contains("_dismiss_overlay"))
        assertTrue(script.contains("_record_board"))
        assertFalse("不能写死按钮坐标", script.contains("screen.tap(360, 640")))
    }

    @Test
    fun uiWiresTheThreeSegments() {
        val screen = read("$app/kotlin/top/m7a/ui/MiyousheScreen.kt")
        assertTrue(screen.contains("MiyousheTab.CHECKIN"))
        assertTrue(screen.contains("MiyousheTab.WISH"))
        assertTrue(screen.contains("MiyousheTab.RECORD"))
        assertTrue(screen.contains("runner.execute(\"checkin\")"))
        assertTrue(screen.contains("runner.execute(\"record\")"))
        assertTrue(screen.contains("com.example.moongazer.MoongazerActivity"))
        assertTrue(screen.contains("com.example.moongazer.RecordSyncActivity"))
        val app = read("$app/kotlin/top/m7a/ui/App.kt")
        assertTrue(app.contains("SubPage.MIYOUSHE -> MiyousheScreen"))
    }

    @Test
    fun releaseKeepRulesProtectBothBridges() {
        val rules = read("proguard-rules.pro")
        assertTrue(rules.contains("com.example.moongazer.MoongazerActivity\$Bridge"))
        assertTrue(rules.contains("top.m7a.MiyousheRunner\$Bridge"))
    }
}
