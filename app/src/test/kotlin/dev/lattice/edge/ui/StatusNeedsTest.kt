package dev.lattice.edge.ui

import android.os.PowerManager
import dev.lattice.edge.ui.theme.SignalKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Status v5: the Needs you list, the summary line and the This phone wording. */
class StatusNeedsTest {
    private fun needs(model: Boolean? = true, mic: Boolean = true, keyboard: Boolean? = true, running: Boolean = false, notif: Boolean = true) =
        statusNeeds(model, mic, keyboard, running, notif).map { it.kind }

    @Test fun nothing_wrong_means_nothing_listed() {
        assertTrue(needs().isEmpty())
    }

    @Test fun values_still_being_read_raise_no_problem() {
        assertTrue(needs(model = null, keyboard = null).isEmpty())
    }

    @Test fun problems_come_most_blocking_first() {
        assertEquals(
            listOf(NeedKind.MODEL, NeedKind.MIC, NeedKind.NOTIFICATIONS, NeedKind.KEYBOARD),
            needs(model = false, mic = false, keyboard = false, running = true, notif = false),
        )
    }

    @Test fun notifications_matter_only_while_the_assistant_runs() {
        assertTrue(needs(running = false, notif = false).isEmpty())
        assertEquals(listOf(NeedKind.NOTIFICATIONS), needs(running = true, notif = false))
    }

    @Test fun summary_counts_needs_then_network() {
        assertEquals("All good · Online", statusSummary(0, online = true))
        assertEquals("1 thing needs you · Offline", statusSummary(1, online = false))
        assertEquals("3 things need you · Online", statusSummary(3, online = true))
    }

    @Test fun battery_heat_and_storage_words() {
        assertEquals("82%", batteryText(82, charging = false))
        assertEquals("82% · charging", batteryText(82, charging = true))
        assertEquals("Normal" to null, thermalText(PowerManager.THERMAL_STATUS_NONE))
        assertEquals("Warm" to SignalKind.CAUTION, thermalText(PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(SignalKind.FAULT, thermalText(PowerManager.THERMAL_STATUS_SEVERE).second)
        assertEquals("12.4 GB free of 128 GB", storageText(12_400_000_000L, 128_000_000_000L))
        assertEquals("0.5 GB free of 64.0 GB", storageText(500_000_000L, 64_000_000_000L))
    }
}
