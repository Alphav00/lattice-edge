package dev.lattice.edge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Runner's plain checks, kept out of the golden suite.
 *
 * These assert behaviour, not pixels, so they keep running while the Paparazzi suites are
 * switched off for a build (see app/build.gradle.kts, -PskipPaparazzi).
 */
class RunnerAssertionsTest {
    @Test fun the_hub_has_exactly_one_runner_node() {
        assertEquals(1, hubNodes(HubUi()).count { it.target == HubTarget.RUNNER })
        assertEquals("Manual", hubNodes(HubUi()).single { it.target == HubTarget.RUNNER }.value)
    }

    @Test fun path_labels_are_words() {
        assertEquals("Out of budget", pathLabel("out_of_budget")); assertEquals("Audit pass", pathLabel("AUDIT_PASS"))
    }
}
