package top.m7a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchFeaturesTest {
    @Test
    fun preflightFlagsMissingPermissionAndGameAsBlockers() {
        val items = buildPreflight(
            notificationsAllowed = true,
            ignoringBatteryOptimizations = true,
            powerSaveMode = false,
            colorCorrectionActive = false,
            hasOplusGameAssistant = false,
            oplus = false,
            permissionReady = false,
            gameClientInstalled = false,
            sdk = 31,
        )
        assertTrue(preflightHasBlocker(items))
        assertEquals(PreflightLevel.ERROR, items.first { it.key == "permission" }.level)
        assertEquals(PreflightLevel.ERROR, items.first { it.key == "game_client" }.level)
    }

    @Test
    fun preflightIsAllClearWhenEverythingIsReady() {
        val items = buildPreflight(
            notificationsAllowed = true,
            ignoringBatteryOptimizations = true,
            powerSaveMode = false,
            colorCorrectionActive = false,
            hasOplusGameAssistant = false,
            oplus = false,
            permissionReady = true,
            gameClientInstalled = true,
            sdk = 31,
        )
        assertFalse(preflightHasBlocker(items))
        assertTrue(items.all { it.level == PreflightLevel.OK })
    }

    @Test
    fun wirelessDebuggingNeedsAndroid11AndWifi() {
        assertTrue(wirelessDebuggingSupported(30, true))
        assertTrue(wirelessDebuggingSupported(34, true))
        assertFalse(wirelessDebuggingSupported(29, true))
        assertFalse(wirelessDebuggingSupported(30, false))
    }

    @Test
    fun settingsBackupRoundTripsCodesAndPreferences() {
        val config = TaskConfig(
            wifiOnlyDownload = true,
            paidQueuePromptMinutes = 45,
            performanceMode = PerformanceMode.HIGH_PERFORMANCE,
            redemptionCodes = listOf("SR8888", "omega"),
            usedCodes = listOf("farewell"),
        )
        val text = settingsBackupJson(config, 1_700_000_000_000L)
        assertTrue(text.contains(SETTINGS_BACKUP_FORMAT))
        val restored = parseSettingsBackup(text)
        assertNotNull(restored)
        assertEquals(true, restored!!.wifiOnlyDownload)
        assertEquals(45, restored.paidQueuePromptMinutes)
        assertEquals(PerformanceMode.HIGH_PERFORMANCE, restored.performanceMode)
        assertEquals(listOf("SR8888", "omega"), restored.redemptionCodes)
        assertEquals(listOf("farewell"), restored.usedCodes)
    }

    @Test
    fun settingsBackupRejectsWrongFormatOrVersion() {
        assertNull(parseSettingsBackup("{}"))
        assertNull(parseSettingsBackup("{\"format\":\"m7a-settings-backup\",\"version\":99,\"config\":{}}"))
        assertNull(parseSettingsBackup("not json"))
    }

    @Test
    fun settingsBackupFileNameHasNoSpaces() {
        val name = settingsBackupFileName(1_700_000_000_000L)
        assertTrue(name.startsWith("m7a-settings-"))
        assertTrue(name.endsWith(".json"))
        assertFalse(name.contains(" "))
    }

    @Test
    fun lowBatteryWarningOnlyOnHighPerformanceAndNotCharging() {
        assertTrue(shouldWarnLowBattery(PerformanceMode.HIGH_PERFORMANCE, 15, false))
        assertFalse(shouldWarnLowBattery(PerformanceMode.HIGH_PERFORMANCE, 15, true))
        assertFalse(shouldWarnLowBattery(PerformanceMode.BALANCED, 15, false))
        assertFalse(shouldWarnLowBattery(PerformanceMode.HIGH_PERFORMANCE, 25, false))
    }

    @Test
    fun stepEventRecordsDuration() {
        val daily = StepId.DAILY.pythonName
        val planned = listOf(StepResult(StepId.DAILY, daily, StepStatus.PENDING))
        val running = planned.onStepEvent(daily, "started", null, nowMs = 1_000L)
        assertEquals(1_000L, running[0].startedAt)
        val done = running.onStepEvent(daily, "succeeded", "完成", nowMs = 4_500L)
        assertEquals(3_500L, done[0].durationMs)
        assertEquals(StepStatus.DONE, done[0].status)
    }

    @Test
    fun timelineRowsShowDurationAndSkipReason() {
        val rows = timelineRows(
            listOf(
                StepResult(StepId.DAILY, "daily", StepStatus.DONE, durationMs = 12_000L),
                StepResult(StepId.ECHO, "echo", StepStatus.DISABLED),
            )
        )
        assertEquals(2, rows.size)
        assertEquals("12.0 秒", rows[0].durationText)
        assertTrue(rows[1].skipped)
    }
}
