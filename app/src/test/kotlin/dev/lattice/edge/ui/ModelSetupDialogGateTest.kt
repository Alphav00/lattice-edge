package dev.lattice.edge.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSetupDialogGateTest {

    @Test
    fun showsOnlyWhenNoModelAndNotDismissed() {
        assertTrue(shouldShowModelSetupDialog(hasModel = false, dismissed = false))
        assertFalse(shouldShowModelSetupDialog(hasModel = true, dismissed = false))
        assertFalse(shouldShowModelSetupDialog(hasModel = false, dismissed = true))
        assertFalse(shouldShowModelSetupDialog(hasModel = true, dismissed = true))
    }
}
