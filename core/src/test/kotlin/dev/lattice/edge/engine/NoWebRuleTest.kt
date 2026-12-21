package dev.lattice.edge.engine

import org.junit.Test
import org.junit.Assert.assertEquals

class NoWebRuleTest {
    @Test fun ruleJoinsBaseWhenToolsOffered() =
        assertEquals("base\n\nrule", LocalPrompt.withToolRule("base", "rule", toolsOffered = true))
    @Test fun noToolsLeavesBaseAlone() =
        assertEquals("base", LocalPrompt.withToolRule("base", "rule", toolsOffered = false))
}
