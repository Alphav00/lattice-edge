package dev.lattice.edge.defense

import dev.lattice.edge.debug.DebugEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/**
 * The Status "Last strike" row can show a fixed label and a time. Nothing else.
 *
 * This test would fail if a host package, the Debug line or a sentence from an attack ever reached
 * the row, including from a malformed or adversarial line.
 */
class StrikeRowTest {
    private val locale = Locale.US
    private val zone = TimeZone.getTimeZone("UTC")

    @Test fun nothing_or_no_known_word_reads_as_none() {
        val junk = listOf(
            null,
            "",
            "appfn:",
            "appfn:done:block-host",
            "done:close-cloud",
            "failed:block-host",
            "com.example.bank",
            "appfn:com.example.bank",
            "appfn:cloud-leak com.example.bank",
            "appfn:cloud-leak\ncom.example.bank",
            "Stopped: cloud was turned off",
            "password=hunter2",
            "Call Alice at 555-0100",
            "threshold=0.70 cloud-leak",
            "/data/user/0/dev.lattice.edge/files/secret.txt",
            "neverAi contains com.example.bank",
            "x".repeat(500),
        )
        for (detail in junk) {
            assertEquals("must show nothing for \"$detail\"", StrikeRow.NONE, StrikeRow.text(detail, 0L, locale, zone))
        }
    }

    @Test fun a_real_word_shows_its_label_and_the_time_only() {
        assertEquals("Cloud access · Jan 1, 00:00", StrikeRow.text("appfn:cloud-leak", 0L, locale, zone))

        for (threat in Threat.entries) {
            val text = StrikeRow.text("appfn:" + threat.word, 0L, locale, zone)
            assertTrue("${threat.name} label missing: $text", text.startsWith(threat.label + " · "))
            // No dot and no slash: a package, a URL or a sentence would bring one.
            assertFalse("$text looks like it leaked a name", text.contains(".") || text.contains("/"))
            assertTrue("$text is too long to be just a label and a time", text.length < 40)
        }
    }

    @Test fun an_empty_word_or_a_missing_time_reads_as_none() {
        assertEquals(StrikeRow.NONE, StrikeRow.text("", 0L, locale, zone))
        assertEquals(StrikeRow.NONE, StrikeRow.text("cloud-leak", null, locale, zone))
    }

    @Test fun a_strike_event_with_sensitive_fields_still_shows_only_its_label_and_time() {
        // The event carries an app name and a duration; the row may read neither of them.
        val event = DebugEvent(
            atMillis = 0L,
            kind = "defense",
            engine = "com.example.bank",
            durationMs = 42L,
            detail = "appfn:cloud-leak",
        )
        val text = StrikeRow.text(event, locale, zone)
        assertEquals("Cloud access · Jan 1, 00:00", text)
        for (leak in listOf("com.example.bank", "42", "appfn", "cloud-leak", "bank", "secret", "account")) {
            assertFalse("leaked $leak in $text", text.contains(leak, ignoreCase = true))
        }

        // A non-strike event cannot take the row, even with a known word in another field.
        assertEquals(StrikeRow.NONE, StrikeRow.text(event.copy(kind = "route"), locale, zone))
    }
}
