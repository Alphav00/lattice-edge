package dev.lattice.edge.egress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpBoardEgressTransportTest {
    @Test
    fun client_hasCallTimeout() {
        val transport = HttpBoardEgressTransport(HttpBoardEgressTransport.EndpointConfig(baseUrl = ""))
        assertTrue("callTimeoutMillis must be positive", transport.client.callTimeoutMillis > 0)
        assertEquals(TelemetryBindingState.DISCONNECTED, transport.bindingState)
        assertEquals(TelemetryBindingState.DISCONNECTED, transport.telemetrySnapshot().bindingState)
    }

    @Test
    fun loopback_reportsLoopbackNeverLive_andBoundsStateHistory() {
        val loopback = LocalLoopbackTransport(maxFrames = 8, maxStateHistory = 5)
        assertEquals(TelemetryBindingState.DISCONNECTED, loopback.bindingState)

        repeat(6) {
            loopback.connect()
            loopback.disconnect()
        }
        loopback.connect()

        val snap = loopback.telemetrySnapshot()
        assertEquals(TelemetryBindingState.LOOPBACK, snap.bindingState)
        assertEquals(LoopbackConnectionState.CONNECTED, snap.connectionState)
        assertEquals(5, snap.stateHistory.size)
        assertTrue(snap.keyframeCount >= 1)
    }
}
