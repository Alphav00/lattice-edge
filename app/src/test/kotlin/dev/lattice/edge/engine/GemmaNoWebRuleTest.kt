package dev.lattice.edge.engine

import org.junit.Test
import org.junit.Assert.assertTrue

/** RCA #5: when no web tool is offered the model is told the web is off and never to claim a search failed. */
class GemmaNoWebRuleTest {
    @Test fun noWebRuleSaysWebIsOffAndForbidsClaimingASearch() {
        val r = GemmaEngine.NO_WEB_RULE
        assertTrue("no web access" in r && "Private" in r && "Never say you tried a search" in r)
    }
    @Test fun toolRuleForbidsClaimingAToolThatWasNeverCalled() = assertTrue("never called" in GemmaEngine.TOOL_RULE)
}
