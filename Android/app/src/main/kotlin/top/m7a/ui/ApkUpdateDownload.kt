package top.m7a.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

internal class UpdateException(val problem: UpdateProblem) : IOException(problem.name)

/**
 * verified=false 表示维护者自己维护的国内直连副本：不按 GitHub 给的 size / SHA-256 校验，
 * 也不做断点续传；sha256 只当缓存文件名用。大小由响应自己给，读到 EOF 即完成。
 */
internal data class ApkDownload(val url: URI, val size: Long, val sha256: String, val verified: Boolean = true)

private val SHA256 = Regex("[0-9a-f]{64}")
private val CONTENT_RANGE = Regex("""bytes ([0-9]+)-([0-9]+)/([0-9]+)""")
private val REDIRECTS = setOf(301, 302, 303, 307, 308)
private const val MAX_APK_BYTES = 2L * 1024 * 1024 * 1024

internal fun normalizeUpdateSha256(text: String): String? =
    text.trim().lowercase().removePrefix("sha256:").trim().takeIf(SHA256::matches)

internal fun httpsUpdateUri(value: String): URI = try {
    URI(value).also {
        if (it.scheme != "https" || it.host.isNullOrEmpty() || it.rawUserInfo != null || it.rawFragment != null) {
            throw UpdateException(UpdateProblem.PACKAGE)
        }
    }
} catch (_: IllegalArgumentException) {
    throw UpdateException(UpdateProblem.PACKAGE)
} catch (_: java.net.URISyntaxException) {
    throw UpdateException(UpdateProblem.PACKAGE)
}

internal fun apkDownload(url: String, size: Long, digest: String, verified: Boolean = true): ApkDownload {
    if (verified && size !in 1..MAX_APK_BYTES) throw UpdateException(UpdateProblem.PACKAGE)
    if (!verified && size < -1L) throw UpdateException(UpdateProblem.PACKAGE)
    val hash = normalizeUpdateSha256(digest) ?: throw UpdateException(UpdateProblem.PACKAGE)
    return ApkDownload(httpsUpdateUri(url), size, hash, verified)
}

/** 缓存文件名用的键；GitHub 没给摘要时用固定占位，免校验副本与安装前查找必须一致。 */
internal fun updateCacheKey(release: UpdateRelease): String =
    normalizeUpdateSha256(release.sha256.orEmpty()) ?: "0".repeat(64)

/** 反向代理的 Range / 206 不可信，只有 GitHub 直连保留可校验的断点续传片段。 */
internal suspend fun transferApk(
    candidate: ApkDownload,
    part: File,
    source: UpdateSource,
    openConnection: (URI) -> HttpsURLConnection = ::openApkConnection,
    progress: suspend (Long, Long) -> Unit,
) {
    // 免校验副本没有可信的预期大小：不续传、不按长度核对，按响应给的总长显示进度。
    val resumable = source.resumable && candidate.verified
    val exact = candidate.size.takeIf { it > 0 }
    try {
        if (!resumable || (exact != null && part.length() > exact)) part.delete()
        if (resumable && part.length() == candidate.size) return
        val offset = if (resumable) part.length() else 0L
        withDownloadConnection(candidate.url, offset, openConnection) { connection, status ->
            val start = when {
                status == 200 -> 0L
                status == 206 && offset > 0 -> {
                    if (!matchesContentRange(connection.getHeaderField("Content-Range"), offset, candidate.size)) {
                        throw UpdateException(UpdateProblem.PACKAGE)
                    }
                    offset
                }
                status == 206 || status == 416 -> throw UpdateException(UpdateProblem.PACKAGE)
                else -> throw UpdateException(UpdateProblem.NETWORK)
            }
            val total = exact ?: connection.contentLengthLong.takeIf { it > 0 } ?: 0L
            val remaining = if (exact != null) exact - start else (total - start).coerceAtLeast(0L)
            val length = connection.contentLengthLong
            if (exact != null && length >= 0 && length != remaining) throw UpdateException(UpdateProblem.PACKAGE)
            val available = checkNotNull(part.parentFile).usableSpace + if (start == 0L) part.length() else 0L
            if (remaining > 0 && available < remaining) throw UpdateException(UpdateProblem.SPACE)
            progress(start, total)
            connection.inputStream.use { input ->
                FileOutputStream(part, start > 0).buffered().use { output ->
                    var received = start
                    var reportedAt = System.nanoTime()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        received += count
                        if (exact != null && received > exact) throw UpdateException(UpdateProblem.PACKAGE)
                        output.write(buffer, 0, count)
                        val now = System.nanoTime()
                        if (now - reportedAt >= 100_000_000 || (exact != null && received == exact)) {
                            progress(received, total)
                            reportedAt = now
                        }
                    }
                    if (exact != null && received != exact) throw UpdateException(UpdateProblem.NETWORK)
                    if (exact == null) progress(received, total)
                }
            }
        }
    } catch (error: Exception) {
        if (!resumable || (error is UpdateException && error.problem == UpdateProblem.PACKAGE)) part.delete()
        currentCoroutineContext().ensureActive()
        throw error
    }
}

internal fun matchesContentRange(header: String?, offset: Long, total: Long): Boolean {
    val range = header?.let(CONTENT_RANGE::matchEntire) ?: return false
    val (start, end, size) = range.destructured
    return start.toLongOrNull() == offset && end.toLongOrNull() == total - 1 && size.toLongOrNull() == total
}

internal suspend fun matchesApkDigest(file: File, size: Long?, sha256: String): Boolean {
    if (!file.isFile || (size != null && file.length() != size)) return false
    val context = currentCoroutineContext()
    val expected = normalizeUpdateSha256(sha256) ?: return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(128 * 1024)
        while (true) {
            context.ensureActive()
            val count = input.read(buffer)
            if (count == -1) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHexString() == expected
}

private suspend fun withDownloadConnection(
    url: URI,
    offset: Long,
    openConnection: (URI) -> HttpsURLConnection,
    use: suspend (HttpsURLConnection, Int) -> Unit,
) {
    val context = currentCoroutineContext()
    var address = url
    repeat(6) {
        context.ensureActive()
        val connection = openConnection(address)
        val redirect = withUpdateConnection(connection) {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
            val status = connection.responseCode
            if (status in REDIRECTS) {
                val location = connection.getHeaderField("Location") ?: throw UpdateException(UpdateProblem.NETWORK)
                try {
                    httpsUpdateUri(address.resolve(location).toString())
                } catch (_: IllegalArgumentException) {
                    throw UpdateException(UpdateProblem.PACKAGE)
                }
            } else {
                context.ensureActive()
                use(connection, status)
                null
            }
        }
        address = redirect ?: return
    }
    throw UpdateException(UpdateProblem.NETWORK)
}

internal fun openApkConnection(address: URI) = address.toURL().openConnection() as HttpsURLConnection

/** 关闭阻塞的 HTTP 读操作，连接本身不依赖协程调度器来响应取消。 */
internal suspend fun <T> withUpdateConnection(
    connection: HttpsURLConnection, use: suspend () -> T,
): T {
    val context = currentCoroutineContext()
    val active = AtomicReference<HttpsURLConnection?>(connection)
    val cancelSignal = CoroutineScope(context).launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        suspendCancellableCoroutine<Unit> { continuation ->
            continuation.invokeOnCancellation { runCatching { active.get()?.disconnect() } }
        }
    }
    try {
        context.ensureActive()
        return use()
    } finally {
        runCatching { active.getAndSet(null)?.disconnect() }
        cancelSignal.cancel()
    }
}
