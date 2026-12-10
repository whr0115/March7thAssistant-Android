package top.m7a.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.m7a.PermissionState
import top.m7a.PreflightAction
import top.m7a.PreflightLevel
import top.m7a.R
import top.m7a.TaskState
import top.m7a.buildPreflight
import top.m7a.preflightHasBlocker

/** 开跑前体检：只在打开这一页时算一次，零常驻、零后台、全部只读检测。 */
@Composable
internal fun PreflightScreen(state: TaskState, device: DeviceInfo, actions: AppActions, navigator: Navigator) {
    val items = buildPreflight(
        notificationsAllowed = device.notificationsAllowed,
        ignoringBatteryOptimizations = device.ignoringBatteryOptimizations,
        powerSaveMode = device.powerSaveMode,
        colorCorrectionActive = device.colorCorrectionActive,
        hasOplusGameAssistant = device.hasOplusGameAssistant,
        oplus = device.oplus,
        permissionReady = state.permission == PermissionState.READY,
        gameClientInstalled = state.config.gameClient in state.installedClients,
        sdk = device.sdk,
    )
    val blocked = preflightHasBlocker(items)
    val toneOf = { level: PreflightLevel -> when (level) {
        PreflightLevel.OK -> Tone.SUCCESS
        PreflightLevel.WARN -> Tone.WARNING
        PreflightLevel.ERROR -> Tone.ERROR
    } }
    val fix: (PreflightAction) -> Unit = { action ->
        when (action) {
            PreflightAction.NOTIFICATIONS -> actions.openNotificationSettings()
            PreflightAction.BATTERY, PreflightAction.APP_SETTINGS -> actions.openAppSettings()
            PreflightAction.POWER_SAVER -> actions.openBatterySaverSettings()
            PreflightAction.DISPLAY -> actions.openDisplaySettings()
            PreflightAction.GAME_ASSISTANT -> actions.openOplusGameAssistant()
            PreflightAction.PERMISSION -> navigator.open(SubPage.GUIDE)
            PreflightAction.GAME_CLIENT -> navigator.openTab(Tab.SETTINGS)
            PreflightAction.NONE -> Unit
        }
    }
    Column(Modifier.fillMaxSize()) {
        SubPageBar(tr(R.string.preflight_title), navigator.back)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BodyText(tr(R.string.preflight_intro))
            Notice(
                if (blocked) tr(R.string.preflight_blocked) else tr(R.string.preflight_ready),
                tone = if (blocked) Tone.ERROR else Tone.SUCCESS,
            )
            SectionLabel(tr(R.string.preflight_checklist))
            PanelCard(padding = PaddingValues(0.dp)) {
                items.forEachIndexed { index, item ->
                    if (index > 0) RowDivider()
                    val tone = toneOf(item.level)
                    SettingRow(
                        title = tr(
                            when (item.key) {
                                "permission" -> R.string.preflight_permission_title
                                "game_client" -> R.string.preflight_game_client_title
                                "notifications" -> R.string.preflight_notifications_title
                                "battery" -> R.string.preflight_battery_title
                                "power_save" -> R.string.preflight_power_save_title
                                "color_correction" -> R.string.preflight_color_correction_title
                                else -> R.string.preflight_game_assistant_title
                            }
                        ),
                        icon = M7Icons.Info,
                        iconTone = tone,
                        value = tr(
                            when (item.level) {
                                PreflightLevel.OK -> R.string.preflight_ok
                                PreflightLevel.WARN -> R.string.preflight_warn
                                PreflightLevel.ERROR -> R.string.preflight_error
                            }
                        ),
                        summary = tr(
                            when (item.key) {
                                "permission" -> R.string.preflight_permission_body
                                "game_client" -> R.string.preflight_game_client_body
                                "notifications" -> R.string.preflight_notifications_body
                                "battery" -> R.string.preflight_battery_body
                                "power_save" -> R.string.preflight_power_save_body
                                "color_correction" -> R.string.preflight_color_correction_body
                                else -> R.string.preflight_game_assistant_body
                            }
                        ),
                        onClick = if (item.action == PreflightAction.NONE) null else ({ fix(item.action) }),
                    )
                }
            }
            Text(
                tr(R.string.preflight_tap_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BigActionButton(
            tr(R.string.preflight_back_start),
            {
                navigator.openTab(Tab.HOME)
                actions.start()
            },
            enabled = !state.busy,
        )
    }
}
