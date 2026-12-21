package dev.lattice.edge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * crunch-v9: the build says which screen-text rules the app runs with.
 *
 * The privacy build keeps them on; only the lab build turns them off. The label and the flag are
 * written in the same build type, so they cannot drift apart.
 */
class LabBuildConfigTest {
    @Test fun the_label_says_which_build_this_is() {
        val lab = BuildConfig.BUILD_LABEL.startsWith("LAB")
        assertEquals(
            "the build label must match the screen-rules flag",
            BuildConfig.SCREEN_RULES_OFF,
            lab,
        )
    }

    @Test fun a_normal_build_keeps_the_screen_rules_on() {
        // The lab variant turns them off on purpose, so this row only speaks for the other builds.
        if (BuildConfig.BUILD_LABEL.startsWith("LAB")) return
        assertFalse("the screen-text rules must be on in a normal build", BuildConfig.SCREEN_RULES_OFF)
    }
}
