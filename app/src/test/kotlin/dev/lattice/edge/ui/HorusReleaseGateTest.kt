package dev.lattice.edge.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusReleaseGateTest {

    @Test
    fun releaseDockTabs_excludeHorus() {
        val releaseTabs = visibleDockTabs(isDebug = false)
        assertFalse("Release dock must not expose Horus", releaseTabs.contains("Horus"))
        assertEquals(listOf("Hub", "Chat", "Prompts", "Settings", "Status"), releaseTabs)
    }

    @Test
    fun debugDockTabs_includeTestsAtTabTests() {
        val debugTabs = visibleDockTabs(isDebug = true)
        assertTrue("Debug dock should expose Tests tab replacing Horus", debugTabs.contains("Tests"))
        assertFalse("Debug dock Horus label replaced by Tests", debugTabs.contains("Horus"))
        assertEquals("Tests", debugTabs[TAB_TESTS])
    }

    @Test
    fun clampDockTab_blocksTestsInRelease_evenFromSavedState() {
        assertEquals(TAB_HUB, clampDockTab(TAB_TESTS, isDebug = false))
        assertEquals(TAB_HUB, clampDockTab(-1, isDebug = false))
        assertEquals(TAB_STATUS, clampDockTab(TAB_STATUS, isDebug = false))
        assertEquals(TAB_TESTS, clampDockTab(TAB_TESTS, isDebug = true))
    }
}
