package dev.lattice.edge.defense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The status row may show a threat word and nothing else. */
class StrikeLogTest {

    @Test fun a_threat_word_is_recognized_with_or_without_the_agent_prefix() {
        assertEquals("cloud-leak", StrikeLog.word("cloud-leak"))
        assertEquals("cloud-leak", StrikeLog.word("appfn:cloud-leak"))
        assertEquals("policy-tamper", StrikeLog.word("appfn:policy-tamper"))
    }

    @Test fun a_step_or_any_other_text_is_not_a_strike() {
        for (line in listOf(
            "appfn:done:block-host",
            "done:close-cloud",
            "failed:block-host",
            "appfn:block-host",
            "com.example.app",
            "appfn:",
            "",
        )) {
            assertNull("must not show \"$line\"", StrikeLog.word(line))
        }
    }

    @Test fun every_threat_has_a_human_label() {
        for (threat in Threat.entries) {
            assertEquals(threat.word, StrikeLog.word(threat.word))
            assert(threat.label.isNotBlank()) { "${threat.name} needs a label" }
        }
    }
}
