package dev.lattice.edge.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSetupDialogGateTest {

    @Test
    fun showsOnlyWhenNoModel_notSnoozedThisSession_andNotOnSettingsTab() {
        assertTrue(
            shouldShowModelSetupDialog(
                hasModel = false,
                snoozedThisSession = false,
                onSettingsTab = false,
            )
        )
        assertFalse(shouldShowModelSetupDialog(hasModel = true, snoozedThisSession = false, onSettingsTab = false))
        assertFalse(shouldShowModelSetupDialog(hasModel = false, snoozedThisSession = true, onSettingsTab = false))
        assertFalse(shouldShowModelSetupDialog(hasModel = false, snoozedThisSession = false, onSettingsTab = true))
    }

    @Test
    fun openSettingsPath_hidesDialogOnlyOnSettingsTab_andReturnsAfterLeavingWithoutModel() {
        // Open Settings is navigation, not dismissal: hidden while on the Settings tab.
        assertFalse(shouldShowModelSetupDialog(hasModel = false, snoozedThisSession = false, onSettingsTab = true))
        // Returning to another tab with no model installed brings the walkthrough back.
        assertTrue(shouldShowModelSetupDialog(hasModel = false, snoozedThisSession = false, onSettingsTab = false))
        // Installing a model ends the walkthrough.
        assertFalse(shouldShowModelSetupDialog(hasModel = true, snoozedThisSession = false, onSettingsTab = false))
    }

    @Test
    fun decisionModelInstall_doesNotCountAsLocalChatModel() {
        // #458 F2: a decision model installed with no LiteRT/GGUF chat file must not suppress the walkthrough.
        assertFalse(
            hasLocalChatModel(
                litertFilePresent = false,
                ggufFilePresent = false,
                decisionModelInstalledMb = 4_096L,
            )
        )
        assertTrue(hasLocalChatModel(litertFilePresent = true, ggufFilePresent = false, decisionModelInstalledMb = null))
        assertTrue(hasLocalChatModel(litertFilePresent = false, ggufFilePresent = true, decisionModelInstalledMb = 4_096L))
    }
}
