package dev.lattice.edge.debug

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabSwitchesTest {
    @Test fun only_a_debuggable_build_with_the_preference_on_turns_screen_rules_off() {
        assertTrue(LabSwitches.screenRulesOff(debuggable = true, prefOn = true))
        assertFalse(LabSwitches.screenRulesOff(debuggable = true, prefOn = false))
        assertFalse(LabSwitches.screenRulesOff(debuggable = false, prefOn = true))
        assertFalse(LabSwitches.screenRulesOff(debuggable = false, prefOn = false))
    }
}
