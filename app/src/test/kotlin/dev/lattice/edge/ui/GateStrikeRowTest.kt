package dev.lattice.edge.ui

import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.defense.StrikeLog
import dev.lattice.edge.defense.StrikeRow
import dev.lattice.edge.defense.Threat
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Status "Last strike" row reads a gate refusal the same way it reads an agent strike.
 *
 * A gate refusal writes `gate:<word>`; an agent call writes `appfn:<word>`. Both must reach the row
 * as the fixed [Threat.label] and the time, and nothing else. This is the row the gate-strike
 * change added, so this test fails if the gate path stops reaching it or starts showing text.
 */
class GateStrikeRowTest {
    private val locale = Locale.US
    private val zone = TimeZone.getTimeZone("UTC")

    @Test fun a_gate_refusal_shows_its_label_and_the_time() {
        assertEquals("Cloud access · Jan 1, 00:00", StrikeRow.text("gate:cloud-leak", 0L, locale, zone))
        for (threat in Threat.entries) {
            assertNotNull("gate word is not a strike: ${threat.word}", StrikeLog.word("gate:" + threat.word))
            val text = StrikeRow.text("gate:" + threat.word, 0L, locale, zone)
            assertTrue("${threat.name} label missing: $text", text.startsWith(threat.label + " · "))
            assertFalse("$text looks like it leaked a name", text.contains(".") || text.contains("/"))
            assertTrue("$text is too long to be just a label and a time", text.length < 40)
        }
    }

    @Test fun a_gate_word_and_an_agent_word_read_the_same() {
        for (threat in Threat.entries) {
            assertEquals(
                "gate and agent strikes disagree for ${threat.name}",
                StrikeRow.text("appfn:" + threat.word, 0L, locale, zone),
                StrikeRow.text("gate:" + threat.word, 0L, locale, zone),
            )
        }
    }

    @Test fun a_gate_line_that_is_not_a_known_word_reads_as_none() {
        val junk = listOf(
            "gate:",
            "gate:done:block-host",
            "gate:com.example.bank",
            "gate:cloud-leak com.example.bank",
            "gate:sensitive password=hunter2",
            "android:gate:cloud-leak",
        )
        for (detail in junk) {
            assertEquals("must show nothing for \"$detail\"", StrikeRow.NONE, StrikeRow.text(detail, 0L, locale, zone))
        }
    }

    @Test fun a_gate_strike_event_reaches_the_row_and_nothing_else() {
        val event = DebugEvent(
            atMillis = 0L,
            kind = "defense",
            engine = "com.example.bank",
            durationMs = 7L,
            detail = "gate:sensitive-field",
        )
        val text = StrikeRow.text(event, locale, zone)
        assertTrue("row did not show the sensitive-field label: $text", text.startsWith("Sensitive field · "))
        for (leak in listOf("com.example.bank", "gate", "bank", "7 ms")) {
            assertFalse("leaked $leak in $text", text.contains(leak, ignoreCase = true))
        }

        assertEquals(StrikeRow.NONE, StrikeRow.text(event.copy(kind = "route"), locale, zone))
        assertEquals(StrikeRow.NONE, StrikeRow.text(event.copy(detail = "gate:"), locale, zone))
    }
}
