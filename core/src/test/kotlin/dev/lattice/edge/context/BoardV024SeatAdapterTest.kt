package dev.lattice.edge.context

import dev.lattice.edge.context.BoardV024SeatAdapter.BoardV024Seat
import dev.lattice.edge.context.BoardV024SeatAdapter.SeatRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardV024SeatAdapterTest {
    @Test
    fun aligned_seats_round_trip_cleanly() {
        assertEquals("S1_ARCHITECT", BoardV024SeatAdapter.toDispatchSeat("s1"))
        assertEquals("S2_BUILDER", BoardV024SeatAdapter.toDispatchSeat("s2"))
        assertEquals("S4_AUDITOR", BoardV024SeatAdapter.toDispatchSeat("s4"))
        assertEquals("S3_OPERATOR", BoardV024SeatAdapter.toDispatchSeat("s6"))
        assertEquals("HUMAN_AUTHORITY", BoardV024SeatAdapter.toDispatchSeat("human"))

        assertEquals(BoardV024Seat.S1, BoardV024SeatAdapter.toBoardSeat("S1_ARCHITECT"))
        assertEquals(BoardV024Seat.S2, BoardV024SeatAdapter.toBoardSeat("S2_BUILDER"))
        assertEquals(BoardV024Seat.S4, BoardV024SeatAdapter.toBoardSeat("S4_AUDITOR"))
        assertEquals(BoardV024Seat.S6, BoardV024SeatAdapter.toBoardSeat("S3_OPERATOR"))
        assertEquals(BoardV024Seat.HUMAN, BoardV024SeatAdapter.toBoardSeat("HUMAN_AUTHORITY"))
    }

    @Test
    fun s3_and_s5_use_dedicated_non_v22_routes_and_never_merge_into_v22_dispatch() {
        val r3 = BoardV024SeatAdapter.resolveRoute("s3")
        assertTrue(r3 is SeatRoute.NonV22BoardRoute)
        assertEquals("board.v024/researcher", (r3 as SeatRoute.NonV22BoardRoute).routeKey)
        assertEquals(BoardV024Seat.S3, r3.boardSeat)

        val r5 = BoardV024SeatAdapter.resolveRoute("s5")
        assertTrue(r5 is SeatRoute.NonV22BoardRoute)
        assertEquals("board.v024/shipper", (r5 as SeatRoute.NonV22BoardRoute).routeKey)
        assertEquals(BoardV024Seat.S5, r5.boardSeat)

        assertThrows(IllegalArgumentException::class.java) {
            BoardV024SeatAdapter.toDispatchSeat("s3") // RESEARCHER must not coerce to S3_OPERATOR
        }
        assertThrows(IllegalArgumentException::class.java) {
            BoardV024SeatAdapter.toDispatchSeat("s5") // SHIPPER must not coerce to S5_WEAVER
        }
    }

    @Test
    fun divergent_dispatch_seats_and_unknown_ids_fail_closed() {
        assertThrows(IllegalArgumentException::class.java) {
            BoardV024SeatAdapter.toBoardSeat("S5_WEAVER")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BoardV024SeatAdapter.toBoardSeat("S6_SCRIBE")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BoardV024SeatAdapter.resolveRoute("s9")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BoardV024SeatAdapter.toDispatchSeat("s9")
        }
    }
}
