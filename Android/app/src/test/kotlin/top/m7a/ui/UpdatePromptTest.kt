package top.m7a.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class UpdatePromptTest {
    private fun available(version: String) = UpdateState.Available(
        UpdateRelease(version, LocalDate.of(2026, 12, 12), "", 165L * 1024 * 1024),
    )

    @Test
    fun newVersionOnHomeScreenWhileIdleGetsOnePrompt() {
        assertEquals("v2026.12.13", shouldPromptUpdate(available("v2026.12.13"), true, false, null))
    }

    @Test
    fun cancelledVersionIsNotPromptedAgain() {
        assertNull(shouldPromptUpdate(available("v2026.12.13"), true, false, "v2026.12.13"))
    }

    @Test
    fun newerVersionAfterCancellationIsPrompted() {
        assertEquals("v2026.12.14", shouldPromptUpdate(available("v2026.12.14"), true, false, "v2026.12.13"))
    }

    @Test
    fun noPromptOnSubPageOrWhileTaskIsRunning() {
        assertNull(shouldPromptUpdate(available("v2026.12.13"), false, false, null))
        assertNull(shouldPromptUpdate(available("v2026.12.13"), true, true, null))
    }

    @Test
    fun noPromptWhenThereIsNoNewVersion() {
        assertNull(shouldPromptUpdate(UpdateState.Idle, true, false, null))
        assertNull(shouldPromptUpdate(UpdateState.Checking, true, false, null))
        assertNull(shouldPromptUpdate(UpdateState.Latest(null), true, false, null))
        assertNull(shouldPromptUpdate(UpdateState.CheckFailed, true, false, null))
        assertNull(shouldPromptUpdate(UpdateState.NoAndroidRelease, true, false, null))
    }
}
