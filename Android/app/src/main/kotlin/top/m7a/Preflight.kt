package top.m7a

/**
 * 开跑前一键体检：把散在首页提示、错误卡、反馈日志里的环境线索收成一张清单。
 * 这里只做纯判定，不读系统、不常驻；页面打开时算一次。
 */
internal enum class PreflightLevel { OK, WARN, ERROR }

internal enum class PreflightAction {
    NONE, NOTIFICATIONS, BATTERY, POWER_SAVER, DISPLAY, GAME_ASSISTANT,
    PERMISSION, GAME_CLIENT, APP_SETTINGS,
}

internal data class PreflightItem(
    val key: String,
    val level: PreflightLevel,
    val action: PreflightAction,
)

/** 每项都是只读检测；null 表示这台机器读不到，按「需留意」处理而不误报红。 */
internal fun buildPreflight(
    notificationsAllowed: Boolean,
    ignoringBatteryOptimizations: Boolean?,
    powerSaveMode: Boolean?,
    colorCorrectionActive: Boolean?,
    hasOplusGameAssistant: Boolean,
    oplus: Boolean,
    permissionReady: Boolean,
    gameClientInstalled: Boolean,
    sdk: Int,
): List<PreflightItem> = buildList {
    add(
        PreflightItem(
            "permission",
            if (permissionReady) PreflightLevel.OK else PreflightLevel.ERROR,
            PreflightAction.PERMISSION,
        )
    )
    add(
        PreflightItem(
            "game_client",
            if (gameClientInstalled) PreflightLevel.OK else PreflightLevel.ERROR,
            PreflightAction.GAME_CLIENT,
        )
    )
    add(
        PreflightItem(
            "notifications",
            if (notificationsAllowed) PreflightLevel.OK else PreflightLevel.WARN,
            if (sdk >= 24) PreflightAction.NOTIFICATIONS else PreflightAction.APP_SETTINGS,
        )
    )
    add(
        PreflightItem(
            "battery",
            when (ignoringBatteryOptimizations) {
                true -> PreflightLevel.OK
                false -> PreflightLevel.WARN
                null -> PreflightLevel.WARN
            },
            PreflightAction.BATTERY,
        )
    )
    add(
        PreflightItem(
            "power_save",
            if (powerSaveMode == true) PreflightLevel.WARN else PreflightLevel.OK,
            PreflightAction.POWER_SAVER,
        )
    )
    add(
        PreflightItem(
            "color_correction",
            if (colorCorrectionActive == true) PreflightLevel.WARN else PreflightLevel.OK,
            PreflightAction.DISPLAY,
        )
    )
    if (oplus) {
        add(
            PreflightItem(
                "game_assistant",
                if (hasOplusGameAssistant) PreflightLevel.WARN else PreflightLevel.OK,
                PreflightAction.GAME_ASSISTANT,
            )
        )
    }
}

internal fun preflightHasBlocker(items: List<PreflightItem>): Boolean =
    items.any { it.level == PreflightLevel.ERROR }
