package top.m7a.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLayoutTest {

    @Test
    fun phonesKeepFullWidthInBothOrientations() {
        assertNull(appLayout(411, false).maxWidthDp)
        assertNull(appLayout(411, true).maxWidthDp)
        assertFalse(appLayout(411, true).useRail)
    }

    @Test
    fun tabletPortraitCentersAt720() {
        val layout = appLayout(800, false)
        assertTrue(layout.maxWidthDp == 720)
        assertFalse(layout.useRail)
    }

    @Test
    fun tabletLandscapeUsesRailAndWiderContent() {
        val layout = appLayout(800, true)
        assertTrue(layout.useRail)
        assertTrue(layout.maxWidthDp == 840)
    }

    @Test
    fun boundaryAt600dp() {
        assertNull(appLayout(599, false).maxWidthDp)
        assertTrue(appLayout(600, false).maxWidthDp == 720)
    }
}
