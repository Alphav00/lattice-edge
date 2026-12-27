package dev.lattice.edge.context

import dev.lattice.edge.context.BoardV024SeatAdapter.BoardV024Seat
import dev.lattice.edge.context.BoardV024SeatAdapter.SeatRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardV024SeatAdapterTest {
    @Test
    fun prefixed_v024_aligned_seats_round_trip_to_final_v22_enum() {
        assertEquals("S1_BUILDER", BoardV024SeatAdapter.toDispatchSeat("V024:s2"))
        assertEquals("S1_BUILDER", BoardV024SeatAdapter.toDispatchSeat("V024:BUILDER"))
        assertEquals("S3_RESEARCHER", BoardV024SeatAdapter.toDispatchSeat("V024:s3"))
        assertEquals("S4_AUDITOR", BoardV024SeatAdapter.toDispatchSeat("V024:s4"))
        assertEquals("HUMAN_AUTHORITY", BoardV024SeatAdapter.toDispatchSeat("V024:human"))

        assertEquals(BoardV024Seat.S2, BoardV024SeatAdapter.toBoardSeat("S1_BUILDER"))
        assertEquals(BoardV024Seat.S3, BoardV024SeatAdapter.toBoardSeat("S3_RESEARCHER"))
        assertEquals(BoardV024Seat.S4, BoardV024SeatAdapter.toBoardSeat("S4_AUDITOR"))
        assertEquals(BoardV024Seat.HUMAN, BoardV024SeatAdapter.toBoardSeat("HUMAN_AUTHORITY"))
    }

    @Test
    fun bare_legacy_aliases_and_unknown_tokens_fail_closed_as_unknown_seat() {
        val bare = listOf("OPERATOR", "agent_a", "s1", "s2", "s3", "s4", "s5", "s6", "human", "RESEARCHER", "V024:s9")
        for (alias in bare) {
            val ex = assertThrows(IllegalArgumentException::class.java) {
                BoardV024SeatAdapter.resolveRoute(alias)
            }
            assertTrue("Expected UNKNOWN_SEAT for '$alias', got: ${ex.message}", ex.message!!.contains("UNKNOWN_SEAT"))
        }
    }

    @Test
    fun non_v22_prefixed_spots_use_dedicated_routes_and_never_coerce() {
        val r1 = BoardV024SeatAdapter.resolveRoute("V024:s1")
        assertTrue(r1 is SeatRoute.NonV22BoardRoute)
        assertEquals("board.v024/architect", (r1 as SeatRoute.NonV22BoardRoute).routeKey)

        val r5 = BoardV024SeatAdapter.resolveRoute("V024:s5")
        assertTrue(r5 is SeatRoute.NonV22BoardRoute)
        assertEquals("board.v024/shipper", (r5 as SeatRoute.NonV22BoardRoute).routeKey)

        val r6 = BoardV024SeatAdapter.resolveRoute("V024:OPERATOR")
        assertTrue(r6 is SeatRoute.NonV22BoardRoute)
        assertEquals("board.v024/operator", (r6 as SeatRoute.NonV22BoardRoute).routeKey)

        assertThrows(IllegalArgumentException::class.java) { BoardV024SeatAdapter.toDispatchSeat("V024:s1") }
        assertThrows(IllegalArgumentException::class.java) { BoardV024SeatAdapter.toDispatchSeat("V024:s5") }
        assertThrows(IllegalArgumentException::class.java) { BoardV024SeatAdapter.toDispatchSeat("V024:s6") }
    }

    @Test
    fun divergent_v22_dispatch_seats_have_no_v024_board_spot() {
        assertThrows(IllegalArgumentException::class.java) { BoardV024SeatAdapter.toBoardSeat("S2_DEBUGGER") }
        assertThrows(IllegalArgumentException::class.java) { BoardV024SeatAdapter.toBoardSeat("S5_WEAVER") }
        assertThrows(IllegalArgumentException::class.java) { BoardV024SeatAdapter.toBoardSeat("S6_ORCHESTRATOR") }
    }
}
