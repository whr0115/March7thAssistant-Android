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
        assertEquals("v2027.2.10", read("$root/assets/config/version.txt").trim())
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
        assertFalse("不能写死按钮坐标", script.contains("screen.tap(360, 640"))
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
    fun v29ExportFixIsFullyPorted() {
        val web = read("$app/assets/moongazer/app.js")
        val index = read("$app/assets/moongazer/index.html")
        val wish = read("$app/kotlin/top/m7a/ui/WishScreen.kt")
        val receiver = read("$app/java/com/example/moongazer/DownloadReceiver.java")
        val activity = read("$app/java/com/example/moongazer/MoongazerActivity.java")
        val exporter = read("$app/java/com/example/moongazer/MgExport.java")
        assertTrue("网页导出未走原生桥", web.contains("MgBridge.exportFile(txt, name)"))
        assertTrue("浏览器/PWA 的导出被误删", web.contains("URL.createObjectURL(blob)"))
        assertTrue("缺 exportFile 桥", activity.contains("void exportFile(String text, String name)"))
        assertTrue("抽卡查询 Tab 缺 exportFile 桥", wish.contains("fun exportFile("))
        assertTrue("未走 MediaStore 公共下载目录", exporter.contains("MediaStore.Downloads.EXTERNAL_CONTENT_URI"))
        assertTrue("导出目录不是 下载/星历", exporter.contains("DIRECTORY_DOWNLOADS + \"/星历\""))
        assertTrue("缺 SAF 兜底", File("$app/java/com/example/moongazer/ExportFallbackActivity.java").isFile)
        assertTrue("缺自导出标记", exporter.contains("SELF_EXPORT_FLAG"))
        assertTrue("pushDone 未另存文件", activity.contains("MgExport.save(MoongazerActivity.this, text, \"接住-\""))
        assertTrue("DownloadReceiver 未忽略自导出文件", receiver.contains("MgExport.EXPORT_PREFIX"))
        assertTrue("handleIntent 未忽略自导出", activity.contains("MgExport.isSelfExport(intent)"))
        val prefix = Regex("EXPORT_PREFIX = \"([^\"]+)\"").find(exporter)?.groupValues?.get(1)
        assertEquals("星历-", prefix)
        // UP 命中、演示数据、装到桌面三块按要求删干净
        assertFalse("UP 命中没删", index.contains("upCard") || web.contains("upName"))
        assertFalse("演示数据没删", index.contains("btnDemo") || web.contains("demoJson"))
        assertFalse("装到桌面没删", index.contains("btnHowInstall") || web.contains("showInstallHelp"))
    }

    @Test
    fun releaseKeepRulesProtectBothBridges() {
        val rules = read("proguard-rules.pro")
        assertTrue(rules.contains("com.example.moongazer.MoongazerActivity\$Bridge"))
        assertTrue(rules.contains("top.m7a.MiyousheRunner\$Bridge"))
    }

    @Test
    fun tasksEntryOpensCheckinOnlyWithoutWishAndRecord() {
        val tasks = read("$app/kotlin/top/m7a/ui/TasksScreen.kt")
        assertTrue("任务页没指向签到专用页", tasks.contains("navigator.open(SubPage.MIYOUSHE_CHECKIN)"))
        assertFalse("任务页仍打开含三段的总入口", tasks.contains("navigator.open(SubPage.MIYOUSHE)"))
        val appSrc = read("$app/kotlin/top/m7a/ui/App.kt")
        assertTrue("缺签到专用页映射", appSrc.contains("SubPage.MIYOUSHE_CHECKIN -> MiyousheScreen(navigator, state.busy, checkinOnly = true)"))
        assertTrue("总入口仍保留三段", appSrc.contains("SubPage.MIYOUSHE -> MiyousheScreen(navigator, state.busy)"))
        val screen = read("$app/kotlin/top/m7a/ui/MiyousheScreen.kt")
        assertTrue("签到专用页没锁 CHECKIN", screen.contains("if (checkinOnly) MiyousheTab.CHECKIN else tab"))
        assertTrue("签到专用页没隐藏分段", screen.contains("if (!checkinOnly) {"))
    }
}
