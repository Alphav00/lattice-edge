package dev.lattice.edge.privacy

import dev.lattice.edge.router.PrivacyFilter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * crunch-v9: the screen-text rules are on by default.
 *
 * The switch was a compile-time `true`, so every build of this line ran with the never-AI list,
 * the deny list, the sensitive-field refusal and the masking off, and the 30 screen-rule tests in
 * :core were red. The rules are now a build choice: this default is the safe one, and the lab
 * build turns them off at start-up (BuildConfig.SCREEN_RULES_OFF).
 */
class PrivacyFilterDefaultTest {
    @Test fun the_screen_rules_are_on_by_default() {
        assertFalse(
            "the screen-text rules must be on unless a build says otherwise",
            PrivacyFilter.SCREEN_RULES_OFF,
        )
    }

    /** The lab build needs the switch at run time, so it stays a var and can be set back. */
    @Test fun a_build_may_turn_the_rules_off_and_on_again() {
        val before = PrivacyFilter.SCREEN_RULES_OFF
        try {
            PrivacyFilter.SCREEN_RULES_OFF = true
            assertTrue("the lab build must be able to turn the rules off", PrivacyFilter.SCREEN_RULES_OFF)
            PrivacyFilter.SCREEN_RULES_OFF = false
            assertFalse(PrivacyFilter.SCREEN_RULES_OFF)
        } finally {
            PrivacyFilter.SCREEN_RULES_OFF = before
        }
    }
}
