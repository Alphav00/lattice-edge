package dev.lattice.edge.egress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLoopbackTransportTest {

    @Test
    fun handshakeTransitions_andPinnedKeyframe() {
        val transport = LocalLoopbackTransport()
        assertEquals(LoopbackConnectionState.DISCONNECTED, transport.connectionState)
        assertEquals(0L, transport.lastSeq)

        val kf = transport.connect()
        assertEquals(LoopbackConnectionState.CONNECTED, transport.connectionState)
        assertEquals(1L, kf.seq)
        assertNull(kf.parentSeq)
        assertEquals(TelemetryFrameKind.KEYFRAME, kf.kind)
        assertTrue(kf.isRecoveryKeyframe)

        assertEquals(
            listOf(
                LoopbackConnectionState.DISCONNECTED,
                LoopbackConnectionState.HANDSHAKING,
                LoopbackConnectionState.CONNECTED,
            ),
            transport.connectionHistory(),
        )
    }

    @Test(expected = IllegalStateException::class)
    fun emitDelta_failsClosedWhenDisconnected() {
        val transport = LocalLoopbackTransport()
        transport.emitDelta("should-fail")
    }

    @Test
    fun deltaEmit_maintainsMonotonicCausalOrdering() {
        val transport = LocalLoopbackTransport()
        val kf = transport.connect()
        val d1 = transport.emitDelta("delta-1", entryId = "e1")
        val d2 = transport.emitDelta("delta-2", entryId = "e2")

        assertEquals(kf.seq + 1L, d1.seq)
        assertEquals(kf.seq, d1.parentSeq)
        assertEquals(d1.seq + 1L, d2.seq)
        assertEquals(d1.seq, d2.parentSeq)
        assertEquals(d2.seq, transport.lastSeq)
    }

    @Test
    fun dropOldestEviction_neverDropsRecoveryKeyframes() {
        val transport = LocalLoopbackTransport(maxFrames = 4)
        val kf = transport.connect()
        repeat(6) { idx ->
            transport.emitDelta("delta-$idx", entryId = "e$idx")
        }

        val retained = transport.telemetryFrames()
        assertEquals(4, retained.size)
        assertTrue("Pinned recovery keyframe must survive eviction", retained.any { it.seq == kf.seq && it.isRecoveryKeyframe })
        assertEquals(listOf(kf.seq, 5L, 6L, 7L), retained.map { it.seq })
    }

    @Test
    fun reconnect_preservesPriorKeyframe_andChainsNewKeyframe() {
        val transport = LocalLoopbackTransport(maxFrames = 8)
        val kf1 = transport.connect()
        val d1 = transport.emitDelta("before-drop")

        val kf2 = transport.reconnect()
        assertEquals(LoopbackConnectionState.CONNECTED, transport.connectionState)
        assertEquals(d1.seq + 1L, kf2.seq)
        assertEquals(d1.seq, kf2.parentSeq)
        assertTrue(kf2.isRecoveryKeyframe)
        assertEquals(listOf(kf1.seq, kf2.seq), transport.pinnedKeyframes().map { it.seq })
    }
}
