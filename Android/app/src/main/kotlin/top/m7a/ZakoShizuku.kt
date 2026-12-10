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
 * 按维护者要求：在线安装的包换回「原版 Shizuku」（RikkaApps/Shizuku），
 * 不再下载二改的 Shizuku-Zako / AxManager。检查更新走 GitHub Releases API，
 * 取最新 release 里第一个 .apk 资产；下载带两个免费加速镜像做兜底。
 *
 * 本机无线调试（小助手自带无线钥匙）完全不需要这个包，那条路径自己配对起服务。
 */

internal const val ZAKO_REPOSITORY = "RikkaApps/Shizuku"
internal const val ZAKO_REPO_URL = "https://github.com/RikkaApps/Shizuku"

private val CHECK_URLS = listOf(
    "https://api.github.com/repos/$ZAKO_REPOSITORY/releases/latest",
    "https://github.kotori.top/https://api.github.com/repos/$ZAKO_REPOSITORY/releases/latest",
)
private val TAG_NAME = Regex(""""tag_name"\s*:\s*"([^"]+)""")
private val APK_DOWNLOAD_URL = Regex(""""browser_download_url"\s*:\s*"([^"]+\.apk)""")
private const val MIN_APK_BYTES = 2L * 1024 * 1024
private const val KEY_BUILD_SHA = "shizuku-release-tag"
private const val KEY_VERSION = "shizuku-version"

internal enum class ZakoPhase { IDLE, CHECKING, DOWNLOADING, READY, FAILED }

internal data class ZakoState(
    val phase: ZakoPhase = ZakoPhase.IDLE,
    /** 展示用：release 的 tag，如 v13.5.4.r1084。 */
    val version: String? = null,
    /** 用来判断有没有新版、也用来给缓存文件命名。 */
    val buildSha: String? = null,
    /** 0..100；服务器没给长度时为 -1。 */
    val percent: Int = -1,
    val message: String? = null,
    val apk: File? = null,
)

private data class Latest(val buildSha: String, val version: String, val apkUrl: String)

internal class ZakoShizukuUpdater(private val context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("zako-shizuku", Context.MODE_PRIVATE)
    private val stateData = MutableStateFlow(ZakoState())
    val state: StateFlow<ZakoState> = stateData.asStateFlow()
    private var job: Job? = null

    /** 复用 update_apk_paths.xml 已开放的 shizuku-install/ 目录，安装时不用新增 FileProvider。 */
    private fun apkFor(buildSha: String): File =
        File(File(context.cacheDir, "shizuku-install").apply { mkdirs() }, "shizuku-$buildSha.apk")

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
                    Log.w("M7AShizuku", "检查原版 Shizuku 更新失败", error)
                    null
                }
            }
            if (latest == null) {
                stateData.value = ZakoState(
                    ZakoPhase.FAILED, cachedVersion,
                    message = "检查更新没成功：可点「离线兜底」装内置兼容包，或到 GitHub 下载原版 Shizuku",
                )
                return@launch
            }
            if (cachedSha == latest.buildSha) {
                val cached = apkFor(latest.buildSha)
                if (validApk(cached)) {
                    stateData.value = ZakoState(
                        ZakoPhase.READY, latest.version, latest.buildSha,
                        message = "已经是最新版，直接用上次下载的安装包",
                        apk = cached,
                    )
                    return@launch
                }
            }
            stateData.value = ZakoState(
                ZakoPhase.DOWNLOADING, latest.version, latest.buildSha,
                message = "发现新版 ${latest.version}，开始下载原版 Shizuku",
            )
            val target = apkFor(latest.buildSha)
            val downloaded = withContext(Dispatchers.IO) {
                try {
                    download(target, latest.apkUrl)
                    true
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w("M7AShizuku", "下载原版 Shizuku 失败", error)
                    false
                }
            }
            if (downloaded && validApk(target)) {
                prefs.edit().putString(KEY_BUILD_SHA, latest.buildSha)
                    .putString(KEY_VERSION, latest.version).apply()
                stateData.value = ZakoState(
                    ZakoPhase.READY, latest.version, latest.buildSha,
                    message = "已下载原版 Shizuku ${latest.version}",
                    apk = target,
                )
            } else {
                target.delete()
                stateData.value = ZakoState(
                    ZakoPhase.FAILED, latest.version, latest.buildSha,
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
        }.onFailure { Log.w("M7AShizuku", "启动安装界面失败", it) }.getOrDefault(false)
    }

    private fun fetchLatest(): Latest {
        var failure: Exception? = null
        for (url in CHECK_URLS) {
            try {
                val body = getText(url, 512 * 1024)
                val tag = TAG_NAME.find(body)?.groupValues?.get(1)
                    ?: throw IOException("响应里没有 release 版本号")
                val apkUrl = APK_DOWNLOAD_URL.find(body)?.groupValues?.get(1)
                    ?: throw IOException("这个 release 里没有 APK 资产")
                if (!apkUrl.startsWith("https://")) throw IOException("下载地址不是 HTTPS")
                return Latest(tag, tag, apkUrl)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure = error
            }
        }
        throw IOException("无法读取原版 Shizuku 的 release 信息", failure)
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

    private fun download(target: File, apkUrl: String) {
        val addresses = listOf(
            apkUrl,
            "https://ghproxy.net/$apkUrl",
            "https://ghfast.top/$apkUrl",
        )
        var failure: Exception? = null
        for (address in addresses) {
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
                    it.name.startsWith("shizuku-") && it.name != target.name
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
