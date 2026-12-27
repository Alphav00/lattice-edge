package dev.lattice.edge.net

import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.debug.DebugLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkLinkStateTest {
    private fun wifi(id: Long, validated: Boolean = true, hasInternet: Boolean = true) = NetworkLinkSnapshot(
        networkId = id,
        transport = NetworkTransport.WIFI,
        hasInternet = hasInternet,
        validated = validated,
    )

    private fun cell(id: Long, validated: Boolean = true, hasInternet: Boolean = true) = NetworkLinkSnapshot(
        networkId = id,
        transport = NetworkTransport.CELLULAR,
        hasInternet = hasInternet,
        validated = validated,
    )

    @Test
    fun initial_state_is_no_val_and_zero_generation() {
        val tracker = NetworkLinkTracker()
        assertEquals(NetworkLinkSnapshot.DISCONNECTED, tracker.state.value)
        assertEquals(NetworkLinkSnapshot.INDICATOR_NO_VAL, tracker.indicator.value)
        assertEquals(0L, tracker.validationGeneration.value)
        assertFalse(tracker.state.value.isValidatedOnline)
    }

    @Test
    fun publishes_wifi_val_cell_val_and_no_val_indicators() {
        val tracker = NetworkLinkTracker()

        val unvalidatedWifi = tracker.onNetworkUpdate(wifi(id = 10L, validated = false))
        assertNotNull(unvalidatedWifi)
        assertEquals(NetworkLinkSnapshot.INDICATOR_NO_VAL, tracker.indicator.value)
        assertFalse(unvalidatedWifi!!.handoffInvalidated)
        assertEquals(0L, tracker.validationGeneration.value)

        val validatedWifi = tracker.onNetworkUpdate(wifi(id = 10L, validated = true))
        assertNotNull(validatedWifi)
        assertEquals(NetworkLinkSnapshot.INDICATOR_WIFI_VAL, tracker.indicator.value)
        assertFalse(validatedWifi!!.handoffInvalidated)
        assertEquals(0L, tracker.validationGeneration.value)

        val validatedCell = tracker.onNetworkUpdate(cell(id = 20L, validated = true))
        assertNotNull(validatedCell)
        assertEquals(NetworkLinkSnapshot.INDICATOR_CELL_VAL, tracker.indicator.value)
        assertTrue(validatedCell!!.handoffInvalidated)
        assertEquals(1L, tracker.validationGeneration.value)
    }

    @Test
    fun handoff_and_validation_loss_invalidate_generation_without_replay() {
        val invalidated = mutableListOf<LinkTransition>()
        val tracker = NetworkLinkTracker(onInvalidated = { invalidated += it })

        tracker.onNetworkUpdate(wifi(id = 1L, validated = true))
        assertEquals(0L, tracker.validationGeneration.value)
        assertTrue(invalidated.isEmpty())

        // Same transport, different validated default network -> handoff invalidation.
        val wifiHandoff = tracker.onNetworkUpdate(wifi(id = 2L, validated = true))
        assertNotNull(wifiHandoff)
        assertTrue(wifiHandoff!!.handoffInvalidated)
        assertEquals(1L, tracker.validationGeneration.value)

        // Loss of NET_CAPABILITY_VALIDATED on same network -> invalidation to NO·VAL.
        val lostValidation = tracker.onNetworkUpdate(wifi(id = 2L, validated = false))
        assertNotNull(lostValidation)
        assertTrue(lostValidation!!.handoffInvalidated)
        assertEquals(NetworkLinkSnapshot.INDICATOR_NO_VAL, tracker.indicator.value)
        assertEquals(2L, tracker.validationGeneration.value)
        assertEquals(2, invalidated.size)
    }

    @Test
    fun ignores_stale_on_lost_for_non_default_network() {
        val tracker = NetworkLinkTracker()
        tracker.onNetworkUpdate(wifi(id = 10L, validated = true))

        assertNull(tracker.onNetworkLost(networkId = 99L))
        assertEquals(NetworkLinkSnapshot.INDICATOR_WIFI_VAL, tracker.indicator.value)
        assertEquals(0L, tracker.validationGeneration.value)

        val lostActive = tracker.onNetworkLost(networkId = 10L)
        assertNotNull(lostActive)
        assertTrue(lostActive!!.handoffInvalidated)
        assertEquals(NetworkLinkSnapshot.INDICATOR_NO_VAL, tracker.indicator.value)
        assertEquals(1L, tracker.validationGeneration.value)
    }

    @Test
    fun records_transitions_through_debug_log_and_journal_sink_without_duplicates() {
        val journalEvents = mutableListOf<DebugEvent>()
        var now = 1_000L
        val debugLog = DebugLog(
            clock = { now.also { now += 100L } },
            sink = { journalEvents += it },
        )
        val tracker = NetworkLinkTracker(
            onDiagnosticEvent = { kind, detail -> debugLog.add(kind, detail = detail) },
        )

        tracker.onNetworkUpdate(wifi(id = 100L, validated = true), reason = "initial")
        // Duplicate identical snapshot must not emit another diagnostic event.
        assertNull(tracker.onNetworkUpdate(wifi(id = 100L, validated = true), reason = "capabilities"))
        tracker.onNetworkUpdate(cell(id = 200L, validated = true), reason = "capabilities")
        tracker.onNetworkLost(networkId = 200L)

        assertEquals(3, journalEvents.size)
        assertEquals(NetworkLinkTracker.KIND_STATE, journalEvents[0].kind)
        assertTrue(journalEvents[0].detail.contains("NO·VAL->WIFI·VAL"))
        assertTrue(journalEvents[0].detail.contains("replay=none"))

        assertEquals(NetworkLinkTracker.KIND_HANDOFF_INVALIDATED, journalEvents[1].kind)
        assertTrue(journalEvents[1].detail.contains("WIFI·VAL->CELL·VAL"))
        assertTrue(journalEvents[1].detail.contains("gen=1"))
        assertTrue(journalEvents[1].detail.contains("replay=none"))

        assertEquals(NetworkLinkTracker.KIND_HANDOFF_INVALIDATED, journalEvents[2].kind)
        assertTrue(journalEvents[2].detail.contains("CELL·VAL->NO·VAL"))
        assertTrue(journalEvents[2].detail.contains("reason=network_lost"))
        assertTrue(journalEvents[2].detail.contains("gen=2"))
        assertEquals(3, debugLog.events.value.size)
    }
}
