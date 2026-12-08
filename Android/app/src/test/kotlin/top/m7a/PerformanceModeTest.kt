package top.m7a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceModeTest {
    @Test
    fun threeTiersWithExpectedPreviewIntervals() {
        assertEquals(
            listOf("POWER_SAVER", "BALANCED", "HIGH_PERFORMANCE"),
            PerformanceMode.entries.map { it.name },
        )
        assertNull(PerformanceMode.POWER_SAVER.previewIntervalMs)
        assertEquals(1000, PerformanceMode.BALANCED.previewIntervalMs!!)
        assertEquals(250, PerformanceMode.HIGH_PERFORMANCE.previewIntervalMs!!)
        assertTrue(
            PerformanceMode.HIGH_PERFORMANCE.previewIntervalMs!! <
                PerformanceMode.BALANCED.previewIntervalMs!!,
        )
    }

    @Test
    fun defaultStillProtectsOldPhones() {
        assertEquals(PerformanceMode.POWER_SAVER, PerformanceMode.entries.first())
    }
}
