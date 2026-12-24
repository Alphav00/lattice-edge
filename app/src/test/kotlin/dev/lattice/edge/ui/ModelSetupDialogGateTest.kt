package dev.lattice.edge.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSetupDialogGateTest {

    @Test
    fun openSettingsPath_hidesDialogOnlyOnSettingsTab_andReturnsAfterLeavingWithoutModel() {
        // Open Settings is navigation, not dismissal: hidden while on the Settings tab.
        assertFalse(shouldShowModelSetupDialog(hasModel = false, snoozed = false, onSettingsTab = true))
        // Returning to another tab with no model installed brings the walkthrough back.
        assertTrue(shouldShowModelSetupDialog(hasModel = false, snoozed = false, onSettingsTab = false))
        // Installing a chat model ends the walkthrough.
        assertFalse(shouldShowModelSetupDialog(hasModel = true, snoozed = false, onSettingsTab = false))
    }

    @Test
    fun laterSnooze_hidesDialogWhileSnoozed() {
        // "Later" hides the walkthrough with no model installed; snoozed=false (fresh launch) is the
        // shows-case asserted by the narrative test above.
        assertFalse(shouldShowModelSetupDialog(hasModel = false, snoozed = true, onSettingsTab = false))
    }

    @Test
    fun hasLocalChatModel_requiresALiteRtOrGgufFile() {
        // #458 F2: only on-disk chat model files count; decision-model state is not consulted.
        assertFalse(hasLocalChatModel(litertFilePresent = false, ggufFilePresent = false))
        assertTrue(hasLocalChatModel(litertFilePresent = true, ggufFilePresent = false))
        assertTrue(hasLocalChatModel(litertFilePresent = false, ggufFilePresent = true))
    }
}
