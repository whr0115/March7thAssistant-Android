package top.m7a.ui

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.net.HttpURLConnection
import java.net.URL

/**
 * 镜像站动不动就死：打开更新页时并发探一遍（并发 ≤3、单条 2 秒超时），
 * 按耗时把快的排前面，并记住上次最快。探测失败的不动位置。
 * 这是低频请求，只在打开更新页时做一次，不常驻、不轮询。
 */
internal const val MIRROR_PROBE_TIMEOUT_MS = 2_000
internal const val MIRROR_PROBE_CONCURRENCY = 3

internal fun rankMirrors(sources: List<UpdateSource>, latencyMs: Map<String, Long>): List<UpdateSource> =
    sources.sortedWith(
        compareBy<UpdateSource> { latencyMs[it.name] ?: Long.MAX_VALUE }
            .thenBy { it.ordinal }
    )

internal suspend fun probeMirrorLatencies(
    sources: List<UpdateSource>,
    timeoutMs: Int = MIRROR_PROBE_TIMEOUT_MS,
    measure: suspend (UpdateSource) -> Long?,
): Map<String, Long> = coroutineScope {
    val gate = Semaphore(MIRROR_PROBE_CONCURRENCY)
    sources.map { source ->
        async {
            gate.withPermit {
                // 单条线路超时只当这条失败，不能把整页的协程取消掉。
                val value = runCatching { withTimeout(timeoutMs.toLong()) { measure(source) } }.getOrNull()
                source.name to value
            }
        }
    }.awaitAll().mapNotNull { (name, value) -> value?.let { name to it } }.toMap()
}

/** HEAD 一下线路域名，只看能不能通、多快，不下载任何字节。 */
internal fun measureMirror(source: UpdateSource, timeoutMs: Int = MIRROR_PROBE_TIMEOUT_MS): Long? {
    val address = when {
        source == UpdateSource.OSS_ALIYUN -> OSS_PROBE_URL
        source.isMirror -> source.prefix.trimEnd('/') + "/"
        else -> GITHUB_RELEASES_URL
    }
    return runCatching {
        val started = System.currentTimeMillis()
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            requestMethod = "HEAD"
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "March7thAssistant-Android")
        }
        try {
            connection.responseCode
            System.currentTimeMillis() - started
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
