package top.m7a.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 测速只展示、不替用户选；OSS 下载完不校验。 */
class UpdateProbeTest {
    private val app = "src/main"
    private fun read(path: String) = File(path).takeIf(File::isFile)?.readText() ?: ""

    @Test
    fun probeRanksByLatencyWithoutChoosingAnything() = runBlocking {
        val latencies = probeMirrorLatencies(
            listOf(UpdateSource.GITHUB, UpdateSource.OSS_ALIYUN, UpdateSource.MIRROR_GHFAST_TOP),
        ) { source ->
            when (source) {
                UpdateSource.MIRROR_GHFAST_TOP -> 30L
                UpdateSource.OSS_ALIYUN -> 120L
                UpdateSource.GITHUB -> null
                else -> null
            }
        }
        assertEquals(30L, latencies["MIRROR_GHFAST_TOP"])
        assertEquals(120L, latencies["OSS_ALIYUN"])
        assertTrue("测不到的线路不该给个假延迟", !latencies.containsKey("GITHUB"))
        val ordered = rankMirrors(UpdateSource.entries.toList(), latencies)
        assertEquals(UpdateSource.MIRROR_GHFAST_TOP, ordered.first())
        assertEquals(UpdateSource.OSS_ALIYUN, ordered[1])
    }

    @Test
    fun updateButtonOpensProbeDialogAndNeverAutoSelectsWinner() {
        val screen = read("$app/kotlin/top/m7a/ui/UpdateScreen.kt")
        val dialog = read("$app/kotlin/top/m7a/ui/UpdateSourceProbeDialog.kt")
        val appUi = read("$app/kotlin/top/m7a/ui/App.kt")
        assertTrue("点更新没弹测速窗", screen.contains("showProbe = true"))
        assertTrue("更新页没挂测速弹窗", screen.contains("UpdateSourceProbeDialog("))
        assertTrue("首页更新弹窗没先弹测速", appUi.contains("updateProbeRequested = true"))
        assertTrue("测速窗没有列出全部线路", dialog.contains("UpdateSource.entries.toList()"))
        assertTrue("测速窗没有延迟展示", dialog.contains("update_probe_ms"))
        org.junit.Assert.assertFalse("还在自动选 winner", screen.contains("preferences.fastestMirror = winner"))
        org.junit.Assert.assertFalse("还在自动把最快线路设成当前线路", screen.contains("source = winner"))
    }

    @Test
    fun storeSkipsValidationForUnverifiedOssCopy() {
        val store = read("$app/kotlin/top/m7a/ui/UpdateApkStore.kt")
        assertTrue("下载后还强制校验", store.contains("if (candidate.verified)"))
        assertTrue("没记免校验标记", store.contains("markUnverified(target.name)"))
        assertTrue("安装前没跳过免校验", store.contains("if (isUnverified(file.name))"))
        assertTrue("重启恢复没跳过免校验", store.contains("return@useCache true"))
        assertTrue("prune 会删掉标记文件", store.contains("it.name != unverifiedMarker().name"))
    }

    @Test
    fun transferSupportsUnknownSizeForOss() {
        val transport = read("$app/kotlin/top/m7a/ui/ApkUpdateDownload.kt")
        assertTrue("免校验副本仍做断点续传", transport.contains("source.resumable && candidate.verified"))
        org.junit.Assert.assertFalse("还按 GitHub 大小强判长度", transport.contains("if (received != candidate.size)"))
    }
}
