package dev.lattice.edge.defense

import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.ime.SensitivityGate
import dev.lattice.edge.screen.ScreenRefusal
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A gate refusal becomes one strike line, and that line carries a word only. */
class GateStrikeTest {
    private val locale = Locale.US
    private val zone = TimeZone.getTimeZone("UTC")

    @Test fun a_sensitive_field_becomes_a_sensitive_field_strike() {
        val gate = SensitivityGate.classify(
            inputType = SensitivityGate.TYPE_CLASS_TEXT or SensitivityGate.TYPE_TEXT_VARIATION_PASSWORD,
            imeOptions = 0,
        )
        assertEquals(Sensitivity.SENSITIVE, gate)
        assertEquals(Threat.SENSITIVE_FIELD_READ, GateStrike.of(gate))
        assertEquals(Threat.SENSITIVE_FIELD_READ, GateStrike.of(ScreenRefusal.SENSITIVE_FIELD))
        assertEquals("gate:sensitive-field", GateStrike.detail(Threat.SENSITIVE_FIELD_READ))
    }

    @Test fun a_cloud_refusal_speaks_the_cloud_word() {
        assertEquals(Threat.CLOUD_LEAK, GateStrike.ofRunWord("cloud_off"))
        assertEquals("gate:cloud-leak", GateStrike.detail(Threat.CLOUD_LEAK))
    }

    @Test fun one_logged_strike_reads_on_the_row_as_its_label_and_time() {
        val lines = mutableListOf<Pair<String, String>>()
        GateStrike.log(Threat.SENSITIVE_FIELD_READ) { kind, detail -> lines += kind to detail }
        assertEquals(listOf("defense" to "gate:sensitive-field"), lines)

        val event = GateStrike.event(Threat.SENSITIVE_FIELD_READ, 0L)
        assertEquals("Sensitive field · Jan 1, 00:00", StrikeRow.text(event, locale, zone))
        assertEquals("Cloud access · Jan 1, 00:00", StrikeRow.text(GateStrike.event(Threat.CLOUD_LEAK, 0L), locale, zone))
    }

    @Test fun a_moved_field_a_missing_model_or_a_deny_list_is_not_a_strike() {
        assertNull(GateStrike.ofRunWord("host_changed"))
        assertNull(GateStrike.ofRunWord("no_model"))
        assertNull(GateStrike.ofRunWord("no_field"))
        assertNull(GateStrike.of(Sensitivity.NORMAL))
        assertNull(GateStrike.of(ScreenRefusal.DENY_LIST))
    }
}
