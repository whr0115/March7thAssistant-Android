package top.m7a.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateOssPriorityTest {

    @Test
    fun userSelectedSourceIsAlwaysFirst() {
        UpdateSource.entries.forEach { source ->
            assertEquals(source.name, source, downloadOrder(source).first())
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
    fun githubIsLastUnlessUserSelectedIt() {
        UpdateSource.entries.filter { it != UpdateSource.GITHUB }.forEach { source ->
            assertEquals(UpdateSource.GITHUB, downloadOrder(source).last())
        }
        assertEquals(UpdateSource.GITHUB, downloadOrder(UpdateSource.GITHUB).first())
    }

    @Test
    fun domesticDirectIsNotForcedAheadOfUserChoice() {
        val order = downloadOrder(UpdateSource.MIRROR_GHFAST_TOP)
        assertEquals(UpdateSource.MIRROR_GHFAST_TOP, order[0])
        assertTrue(order.indexOf(UpdateSource.OSS_ALIYUN) > 0)
        assertEquals(UpdateSource.GITHUB, order.last())
    }

    @Test
    fun ossUrlPointsAtTheDomesticBucket() {
        assertEquals(
            "https://whrlzy.oss-cn-qingdao.aliyuncs.com/March7thAssistant_android.whr",
            OSS_APK_URL,
        )
    }

    @Test
    fun ossDownloadDoesNotUseGithubSizeOrVerification() {
        val digest = "a".repeat(64)
        val release = UpdateRelease(
            "v2026.12.14", null, "", 165L * 1024 * 1024,
            digest, assetName = "March7thAssistant_android.apk",
        )
        val apk = githubApkDownload(release, UpdateSource.OSS_ALIYUN)
        assertEquals(OSS_APK_URL, apk.url.toString())
        assertFalse("阿里云下完不该再按 GitHub 摘要校验", apk.verified)
        assertTrue("免校验副本的大小由响应自己给", apk.size < 0)
        assertEquals(digest, updateCacheKey(release))
        // GitHub 直连与代理仍然校验
        assertTrue(githubApkDownload(release, UpdateSource.GITHUB).verified)
        assertTrue(githubApkDownload(release, UpdateSource.MIRROR_GHFAST_TOP).verified)
    }
}
