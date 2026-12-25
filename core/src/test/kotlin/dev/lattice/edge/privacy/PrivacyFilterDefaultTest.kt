package dev.lattice.edge.privacy

import dev.lattice.edge.router.PrivacyFilter
import dev.lattice.edge.screen.ScreenRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The screen-text rules are always on. There is no lab build or debug switch that turns them off.
 */
class PrivacyFilterDefaultTest {
    @Test fun off_device_tools_stay_blocked() {
        assertTrue("off-device tools must stay blocked", PrivacyFilter.TOOLS_BLOCKED)
    }

    @Test fun screen_number_masking_runs_with_no_switch() {
        assertEquals(ScreenRedactor.MASK_CARD, ScreenRedactor.mask("4111 1111 1111 1111"))
    }
}
