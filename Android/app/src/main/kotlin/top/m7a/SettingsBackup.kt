package top.m7a

/**
 * 设置备份：把整份 TaskConfig 包一层带格式标记的 json。
 * 换机 / 重装后导入，兑换码、已用码、排队阈值、档位、下载线路、接管偏好都会回来。
 */
internal const val SETTINGS_BACKUP_FORMAT = "m7a-settings-backup"
internal const val SETTINGS_BACKUP_VERSION = 1

internal fun settingsBackupJson(config: TaskConfig, exportedAt: Long = System.currentTimeMillis()): String =
    Json.encode(
        linkedMapOf(
            "format" to SETTINGS_BACKUP_FORMAT,
            "version" to SETTINGS_BACKUP_VERSION,
            "exported_at" to exportedAt,
            "config" to Json.decode(config.encode()),
        )
    )

/** 不是本格式的、版本不认的、缺 config 的一律拒绝，避免把乱七八糟的文件灌进设置。 */
internal fun parseSettingsBackup(text: String?): TaskConfig? {
    val root = text?.let { runCatching { Json.decode(it) }.getOrNull() } as? Map<*, *> ?: return null
    if (root["format"] != SETTINGS_BACKUP_FORMAT) return null
    if ((root["version"] as? Number)?.toInt() != SETTINGS_BACKUP_VERSION) return null
    val config = root["config"] as? Map<*, *> ?: return null
    val restored = decodeTaskConfig(Json.encode(config))
    return restored.takeIf { it.isValid }
}

/** 导出文件名：m7a-settings-2026-12-10.json，不带空格和特殊字符。 */
internal fun settingsBackupFileName(exportedAt: Long): String {
    val date = java.time.Instant.ofEpochMilli(exportedAt)
        .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
    return "m7a-settings-$date.json"
}
