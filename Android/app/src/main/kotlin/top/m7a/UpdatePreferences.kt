package top.m7a

import android.content.Context
import top.m7a.ui.UpdateChannel
import top.m7a.ui.UpdateSource

/** 旧版存档里已下线的来源值匹配不到新枚举时会自然回落到 GitHub 直连。 */
internal class UpdatePreferences(context: Context) {
    private val prefs = context.getSharedPreferences("app-update", Context.MODE_PRIVATE)

    var source: UpdateSource
        get() {
            val saved = prefs.getString("source", null)
            return UpdateSource.entries.firstOrNull { it.name == saved } ?: UpdateSource.GITHUB
        }
        set(value) {
            prefs.edit().putString("source", value.name).apply()
        }

    var channel: UpdateChannel
        get() = if (prefs.getBoolean("include-prerelease", false)) UpdateChannel.BETA else UpdateChannel.STABLE
        set(value) {
            prefs.edit().putBoolean("include-prerelease", value.includesPrerelease).remove("detected-version").apply()
        }

    val detectedVersion: String? get() = prefs.getString("detected-version", null)

    fun setDetectedVersion(version: String?) {
        prefs.edit().putString("detected-version", version).apply()
    }
}
