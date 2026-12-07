package top.m7a

import android.app.Activity
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.m7a.ui.apkInstallIntent
import java.io.File
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/*
 * 授权服务换成用户自己的仓库 whr0115/Shizuku-Zako（当前是 AxManager / Axeron，
 * 兼容 Shizuku API）。该仓库没有 Releases，CI 会把每次成功构建的 debug APK
 * 推到 ci-output 分支，文件名固定 zako-debug.apk。
 *
 * 「先检查更新」= 先读 ci-output 分支最新提交的 sha，和本地已缓存的比对：
 * 相同就直接复用上次下载的安装包（不重复下 40 多 MB），不同才下载。
 * 查不到版本也不拦着，直接下载当前最新版。
 */

internal const val ZAKO_REPOSITORY = "whr0115/Shizuku-Zako"
internal const val ZAKO_REPO_URL = "https://github.com/whr0115/Shizuku-Zako"
internal const val ZAKO_OUTPUT_BRANCH = "ci-output"
internal const val ZAKO_APK_NAME = "zako-debug.apk"

private val CHECK_URLS = listOf(
    "https://api.github.com/repos/$ZAKO_REPOSITORY/commits/$ZAKO_OUTPUT_BRANCH",
    "https://github.kotori.top/https://api.github.com/repos/$ZAKO_REPOSITORY/commits/$ZAKO_OUTPUT_BRANCH",
)
private val APK_URLS = listOf(
    "https://raw.githubusercontent.com/$ZAKO_REPOSITORY/$ZAKO_OUTPUT_BRANCH/$ZAKO_APK_NAME",
    "https://github.com/$ZAKO_REPOSITORY/raw/refs/heads/$ZAKO_OUTPUT_BRANCH/$ZAKO_APK_NAME",
    "https://github.kotori.top/https://raw.githubusercontent.com/$ZAKO_REPOSITORY/$ZAKO_OUTPUT_BRANCH/$ZAKO_APK_NAME",
)
private val BUILD_SHA = Regex("\"sha\"\\s*:\\s*\"([0-9a-f]{40})\"")
private val SOURCE_SHA = Regex("debug APK for ([0-9a-f]{7,40})")
private const val MIN_APK_BYTES = 10L * 1024 * 1024
private const val KEY_BUILD_SHA = "zako-build-sha"
private const val KEY_VERSION = "zako-version"

internal enum class ZakoPhase { IDLE, CHECKING, DOWNLOADING, READY, FAILED }

internal data class ZakoState(
    val phase: ZakoPhase = ZakoPhase.IDLE,
    /** 展示用：源码短提交号，如 41beea5。 */
    val version: String? = null,
    /** ci-output 分支提交号，用来判断有没有新版。 */
    val buildSha: String? = null,
    /** 0..100；服务器没给长度时为 -1。 */
    val percent: Int = -1,
    val message: String? = null,
    val apk: File? = null,
)

private data class Latest(val buildSha: String, val version: String)

internal class ZakoShizukuUpdater(private val context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("zako-shizuku", Context.MODE_PRIVATE)
    private val stateData = MutableStateFlow(ZakoState())
    val state: StateFlow<ZakoState> = stateData.asStateFlow()
    private var job: Job? = null

    /** 复用 update_apk_paths.xml 已开放的 shizuku-install/ 目录，安装时不用新增 FileProvider。 */
    private fun apkFor(buildSha: String): File =
        File(File(context.cacheDir, "shizuku-install").apply { mkdirs() }, "zako-$buildSha.apk")

    /** 点一次完成：检查更新 →（有新版才）下载 → 就绪，等待用户点安装。 */
    fun checkAndDownload() {
        if (job?.isActive == true) return
        job = scope.launch {
            val cachedSha = prefs.getString(KEY_BUILD_SHA, null)
            val cachedVersion = prefs.getString(KEY_VERSION, null)
            stateData.value = ZakoState(ZakoPhase.CHECKING, version = cachedVersion)
            val latest: Latest? = withContext(Dispatchers.IO) {
                try {
                    fetchLatest()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w("M7AZako", "检查 Zako 更新失败", error)
                    null
                }
            }
            val buildSha = latest?.buildSha ?: "latest"
            val version = latest?.version ?: cachedVersion ?: "最新版"
            if (latest != null && cachedSha == latest.buildSha) {
                val cached = apkFor(latest.buildSha)
                if (validApk(cached)) {
                    stateData.value = ZakoState(
                        ZakoPhase.READY, version, latest.buildSha,
                        message = "已经是最新版，直接用上次下载的安装包",
                        apk = cached,
                    )
                    return@launch
                }
            }
            if (latest == null) {
                stateData.value = ZakoState(
                    ZakoPhase.CHECKING, version, buildSha,
                    message = "检查更新没成功，直接下载当前最新版",
                )
            } else {
                stateData.value = ZakoState(
                    ZakoPhase.CHECKING, version, latest.buildSha,
                    message = "发现新版 $version，开始下载",
                )
            }
            val target = apkFor(buildSha)
            stateData.value = stateData.value.copy(phase = ZakoPhase.DOWNLOADING, percent = -1)
            val downloaded = withContext(Dispatchers.IO) {
                try {
                    download(target)
                    true
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w("M7AZako", "下载 Zako 失败", error)
                    false
                }
            }
            if (downloaded && validApk(target)) {
                prefs.edit().putString(KEY_BUILD_SHA, buildSha).putString(KEY_VERSION, version).apply()
                stateData.value = ZakoState(
                    ZakoPhase.READY, version, buildSha,
                    message = "已下载最新版 $version（约 43 MB）",
                    apk = target,
                )
            } else {
                target.delete()
                stateData.value = ZakoState(
                    ZakoPhase.FAILED, version, buildSha,
                    message = "下载失败：检查网络后点重试；急着用可点「离线兜底」装内置兼容包",
                )
            }
        }
    }

    fun install(activity: Activity): Boolean {
        val apk = stateData.value.apk ?: return false
        if (!validApk(apk)) return false
        return runCatching {
            activity.startActivity(apkInstallIntent(context, apk))
            true
        }.onFailure { Log.w("M7AZako", "启动安装界面失败", it) }.getOrDefault(false)
    }

    private fun fetchLatest(): Latest {
        var failure: Exception? = null
        for (url in CHECK_URLS) {
            try {
                val body = getText(url, 256 * 1024)
                val sha = BUILD_SHA.find(body)?.groupValues?.get(1)
                    ?: throw IOException("响应里没有构建号")
                val version = SOURCE_SHA.find(body)?.groupValues?.get(1)?.take(7) ?: sha.take(7)
                return Latest(sha, version)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure = error
            }
        }
        throw IOException("无法读取 Zako 构建信息", failure)
    }

    private fun getText(address: String, limit: Int): String {
        val connection = open(address, 5_000)
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val bytes = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > limit) throw IOException("响应过大")
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
            return bytes.decodeToString(throwOnInvalidSequence = true)
        } finally {
            connection.disconnect()
        }
    }

    private fun download(target: File) {
        var failure: Exception? = null
        for (address in APK_URLS) {
            val part = File(target.parentFile, target.name + ".part")
            try {
                val connection = open(address, 15_000)
                try {
                    if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
                    val total = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                    var written = 0L
                    connection.inputStream.use { input ->
                        part.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                written += count
                                if (total > 0) {
                                    val percent = (written * 100 / total).toInt().coerceIn(0, 99)
                                    stateData.value = stateData.value.copy(percent = percent)
                                }
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
                if (!validApk(part)) throw IOException("下载内容不是有效 APK（${part.length()} 字节）")
                target.delete()
                if (!part.renameTo(target)) throw IOException("无法保存安装包")
                target.parentFile?.listFiles()?.filter {
                    it.name.startsWith("zako-") && it.name != target.name
                }?.forEach { it.delete() }
                return
            } catch (error: CancellationException) {
                part.delete()
                throw error
            } catch (error: Exception) {
                part.delete()
                failure = error
            }
        }
        throw IOException("所有下载地址都不可用", failure)
    }

    private fun open(address: String, timeoutMs: Int): HttpsURLConnection {
        var uri = URI(address)
        repeat(4) {
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "March7thAssistant-Android")
            val status = connection.responseCode
            if (status in setOf(301, 302, 303, 307, 308)) {
                val next = uri.resolve(connection.getHeaderField("Location") ?: "")
                connection.disconnect()
                require(next.scheme == "https") { "下载地址不是 HTTPS" }
                uri = next
                return@repeat
            }
            return connection
        }
        throw IOException("重定向次数过多")
    }

    private fun validApk(file: File): Boolean = runCatching {
        file.isFile && file.length() >= MIN_APK_BYTES && file.inputStream().use {
            it.read() == 'P'.code && it.read() == 'K'.code
        }
    }.getOrDefault(false)
}
