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

    /** 上次测速最快的线路，下次打开更新页默认选中；测速失败时保持原值。 */
    var fastestMirror: UpdateSource?
        get() = prefs.getString("fastest-mirror", null)?.let { saved ->
            UpdateSource.entries.firstOrNull { it.name == saved }
        }
        set(value) {
            val editor = prefs.edit()
            if (value == null) {
                editor.remove("fastest-mirror")
            } else {
                editor.putString("fastest-mirror", value.name)
            }
            editor.apply()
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

    /** 更新弹窗里点过「取消」的版本；同一版本不再反复弹，出现更新的版本会重新问。 */
    var promptDismissedVersion: String?
        get() = prefs.getString("update-prompt-dismissed", null)
        set(value) {
            val editor = prefs.edit()
            if (value == null) {
                editor.remove("update-prompt-dismissed")
            } else {
                editor.putString("update-prompt-dismissed", value)
            }
            editor.apply()
        }
}
