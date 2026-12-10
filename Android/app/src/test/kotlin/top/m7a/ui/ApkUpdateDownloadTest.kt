package top.m7a.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import javax.net.ssl.HttpsURLConnection

class ApkUpdateDownloadTest {
    @get:Rule val temporary = TemporaryFolder()
    private val bytes = "signed apk fixture".encodeToByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
    private val apk = apkDownload("https://example.test/update.apk", bytes.size.toLong(), "sha256:$digest")

    @Test
    fun directSourcesAreGitHubAndDomesticOssWhileMirrorsAreFreeProxies() {
        // 阿里云 OSS 是国内直连副本，不是反向代理，所以非镜像线路现在有两条。
        val direct = UpdateSource.entries.filter { !it.isMirror }
        val mirrors = UpdateSource.entries.filter { it.isMirror }
        assertEquals(2, direct.size)
        assertTrue(direct.containsAll(listOf(UpdateSource.GITHUB, UpdateSource.OSS_ALIYUN)))
        assertTrue(UpdateSource.GITHUB.resumable)
        assertTrue(UpdateSource.OSS_ALIYUN.resumable)
        mirrors.forEach {
            assertTrue(it.prefix.startsWith("https://"))
            assertTrue(it.prefix.endsWith("/"))
            assertFalse(it.resumable)
            assertEquals(GITHUB_RELEASES_URL, it.pageUrl)
        }
        // 镜像站动不动就失效，必须给足候选。
        assertTrue(mirrors.size >= 5)
    }

    @Test
    fun mirrorAlwaysStartsAtZeroAndNeverUsesRange() = runBlocking {
        val part = temporary.newFile().apply { writeText("stale bytes") }
        val transport = Response(200, bytes)
        val offsets = mutableListOf<Long>()

        transferApk(apk, part, UpdateSource.MIRROR_GHPROXY_NET, { transport }) { count, _ -> offsets += count }

        assertNull(transport.range)
        assertEquals(0L, offsets.first())
        assertArrayEquals(bytes, part.readBytes())
        assertTrue(matchesApkDigest(part, apk.size, apk.sha256))
        assertFalse(matchesApkDigest(part, apk.size, "0".repeat(64)))
    }

    @Test
    fun retryKeepsGitHubPartialButDiscardsMirrorPartial() = runBlocking {
        val github = temporary.newFile()
        val mirror = temporary.newFile()
        for ((file, source) in listOf(github to UpdateSource.GITHUB, mirror to UpdateSource.MIRROR_GHPROXY_NET)) {
            val incomplete = Response(200, bytes.copyOf(7), length = apk.size)
            assertNotNull(runCatching { transferApk(apk, file, source, { incomplete }) { _, _ -> } }.exceptionOrNull())
        }
        assertEquals(7L, github.length())
        assertFalse(mirror.exists())
        val response = Response(206, bytes.copyOfRange(7, bytes.size), contentRange = "bytes 7-${bytes.lastIndex}/${bytes.size}")

        transferApk(apk, github, UpdateSource.GITHUB, { response }) { _, _ -> }

        assertEquals("bytes=7-", response.range)
        assertArrayEquals(bytes, github.readBytes())
    }

    @Test
    fun githubReplacesPartialIfServerSendsAFullResponse() = runBlocking {
        val part = temporary.newFile().apply { writeText("old") }
        val response = Response(200, bytes)

        transferApk(apk, part, UpdateSource.GITHUB, { response }) { _, _ -> }

        assertEquals("bytes=3-", response.range)
        assertArrayEquals(bytes, part.readBytes())
    }

    @Test
    fun everySourceRejectsMismatchedRange() = runBlocking {
        for (source in UpdateSource.entries) {
            val part = temporary.newFile().apply { writeBytes(bytes.copyOf(7)) }
            val response = Response(206, bytes.copyOfRange(7, bytes.size), contentRange = "bytes 8-${bytes.lastIndex}/${bytes.size}")
            val error = runCatching { transferApk(apk, part, source, { response }) { _, _ -> } }.exceptionOrNull()

            assertEquals(UpdateProblem.PACKAGE, (error as? UpdateException)?.problem)
            assertFalse(part.exists())
        }
    }

    @Test(timeout = 5000)
    fun cancellingMirrorClosesTheConnectionAndRemovesThePartialFile() = runBlocking {
        val part = temporary.newFile()
        val reading = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val response = object : Response(200, bytes) {
            override fun getInputStream() = object : InputStream() {
                override fun read(): Int {
                    reading.complete(Unit)
                    closed.await()
                    throw IOException("disconnected")
                }
            }
            override fun disconnect() { closed.countDown() }
        }
        val job = launch(Dispatchers.IO) {
            transferApk(apk, part, UpdateSource.MIRROR_GHPROXY_NET, { response }) { _, _ -> }
        }

        reading.await()
        job.cancelAndJoin()

        assertFalse(part.exists())
        assertEquals(0L, closed.count)
    }

    @Test
    fun everyMirrorRewritesTheSameGithubReleaseUrl() {
        val release = UpdateRelease("v2026.12.9", null, "", apk.size, apk.sha256,
            assetName = LEGACY_ANDROID_ASSET)
        val direct = githubApkDownload(release, UpdateSource.GITHUB)
        assertTrue(direct.url.toString().startsWith(GITHUB_RELEASES_URL))
        assertTrue(direct.url.toString().endsWith(LEGACY_ANDROID_ASSET))
        UpdateSource.entries.filter { it.isMirror }.forEach { source ->
            val mirrored = githubApkDownload(release, source)
            assertEquals(source.prefix + direct.url.toString(), mirrored.url.toString())
            assertEquals(direct.size, mirrored.size)
            assertEquals(direct.sha256, mirrored.sha256)
        }
    }

    private open class Response(
        private val code: Int,
        private val body: ByteArray,
        private val length: Long = body.size.toLong(),
        private val contentRange: String? = null,
    ) : HttpsURLConnection(URL("https://example.test/update.apk")) {
        val range: String? get() = getRequestProperty("Range")
        override fun getResponseCode() = code
        override fun getContentLengthLong() = length
        override fun getHeaderField(name: String) = contentRange.takeIf { name == "Content-Range" }
        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = ""
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }
}
