package top.m7a.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateOssPriorityTest {

    @Test
    fun domesticDirectIsAlwaysFirstNoMatterWhichSourceIsSelected() {
        UpdateSource.entries.forEach { source ->
            assertEquals(source.name, UpdateSource.OSS_ALIYUN, downloadOrder(source).first())
        }
    }

    @Test
    fun everySourceIsTriedExactlyOnce() {
        UpdateSource.entries.forEach { source ->
            val order = downloadOrder(source)
            assertEquals(UpdateSource.entries.toSet(), order.toSet())
            assertEquals(order.size, order.distinct().size)
        }
    }

    @Test
    fun selectedMirrorComesRightAfterDomesticDirect() {
        val order = downloadOrder(UpdateSource.MIRROR_GHFAST_TOP)
        assertEquals(UpdateSource.OSS_ALIYUN, order[0])
        assertEquals(UpdateSource.MIRROR_GHFAST_TOP, order[1])
        assertEquals(UpdateSource.GITHUB, order.last())
    }

    @Test
    fun ossUrlPointsAtTheDomesticBucket() {
        assertEquals(
            "https://whrlzy.oss-cn-qingdao.aliyuncs.com/March7thAssistant_android.apk",
            OSS_APK_URL,
        )
    }

    @Test
    fun ossDownloadKeepsGithubSizeAndDigest() {
        val digest = "a".repeat(64)
        val release = UpdateRelease(
            "v2026.12.14", null, "", 165L * 1024 * 1024,
            digest, assetName = "March7thAssistant_android.apk",
        )
        val apk = githubApkDownload(release, UpdateSource.OSS_ALIYUN)
        assertEquals(OSS_APK_URL, apk.url.toString())
        assertEquals(release.sizeBytes, apk.size)
        assertEquals(digest, apk.sha256)
    }
}
