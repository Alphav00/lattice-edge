package dev.lattice.edge.ui

import dev.lattice.edge.hex.ConstantStatus
import dev.lattice.edge.hex.HexBaseline
import dev.lattice.edge.hex.SystemConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemConstantsRowsTest {
    @Test fun every_constant_in_the_app_matches_the_baseline() {
        val checks = systemConstantChecks()
        val off = checks.filter { it.status != ConstantStatus.MATCH }
        assertTrue("Left the Hex baseline (change HexBaseline.VALUES and docs/HEX_CONSTANTS.md in the same pull request): " +
            off.joinToString { "${it.constant.id}=${it.constant.value}, baseline ${it.baseline}" }, off.isEmpty())
        assertTrue(SystemConstants.holds(checks))
    }

    @Test fun the_rows_cover_the_whole_baseline_once() {
        val ids = systemConstantChecks().map { it.constant.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(HexBaseline.VALUES.keys, ids.toSet())
        assertEquals(HexBaseline.APP_IDS, appSystemConstants().map { it.id }.toSet())
    }

    @Test fun saved_settings_show_as_the_users_own_values() {
        val checks = systemConstantChecks(fallbackWaitSeconds = 45, bubbleDp = 100).associateBy { it.constant.id }
        assertEquals(ConstantStatus.CUSTOM, checks.getValue("fallback.wait").status)
        assertEquals("45 s", checks.getValue("fallback.wait").valueText)
        assertEquals("Your setting. The default is 20 s", checks.getValue("fallback.wait").stateText)
        assertEquals(ConstantStatus.CUSTOM, checks.getValue("overlay.bubble").status)
        assertTrue(SystemConstants.holds(checks.values.toList()))
    }

    @Test fun settings_left_at_their_defaults_match() {
        val checks = systemConstantChecks(fallbackWaitSeconds = 20, bubbleDp = 60)
        assertTrue(checks.all { it.status == ConstantStatus.MATCH })
    }
}
