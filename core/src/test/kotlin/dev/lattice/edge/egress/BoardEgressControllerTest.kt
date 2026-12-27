package dev.lattice.edge.egress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardEgressControllerTest {
    @Test
    fun loopback_round_trip_validates_enqueues_sends_and_receives_receipt() {
        val controller = BoardEgressController(transport = LocalLoopbackTransport())

        val result = controller.send(
            targetSeat = "S4_AUDITOR",
            message = "Phase 1 egress check ready for independent review.",
            boldMove = "Ship direct Compose egress with fail-closed v2.2 gate.",
        )

        assertTrue("Expected Accepted, got $result", result is EgressSendResult.Accepted)
        val sent = (result as EgressSendResult.Accepted).entry
        assertEquals(EgressStatus.SENT, sent.status)
        assertEquals("S4_AUDITOR", sent.targetSeat)

        val feed = controller.feed()
        assertEquals(2, feed.size)
        assertEquals(EgressStatus.NOT_VERIFIED, feed[0].status)
        assertEquals(EgressStatus.SENT, feed[1].status)
    }

    @Test
    fun optional_bold_move_omitted_still_sends_cleanly() {
        val controller = BoardEgressController(transport = LocalLoopbackTransport())
        val result = controller.send(
            targetSeat = "S1_BUILDER",
            message = "Ping without optional bold_move field.",
            boldMove = null,
        )
        assertTrue(result is EgressSendResult.Accepted)
    }

    @Test
    fun fail_closed_rejects_bare_legacy_seat_blank_message_and_bad_bold_move() {
        val controller = BoardEgressController(transport = LocalLoopbackTransport())

        val badSeat = controller.send(targetSeat = "OPERATOR", message = "Hello")
        assertTrue(badSeat is EgressSendResult.RejectedValidation)
        assertTrue((badSeat as EgressSendResult.RejectedValidation).reasons.any { it.contains("UNKNOWN_SEAT") })

        val badMsg = controller.send(targetSeat = "S1_BUILDER", message = "   ")
        assertTrue(badMsg is EgressSendResult.RejectedValidation)

        val tooLong = controller.send(targetSeat = "S1_BUILDER", message = "ok", boldMove = "x".repeat(1025))
        assertTrue(tooLong is EgressSendResult.RejectedValidation)
        assertTrue((tooLong as EgressSendResult.RejectedValidation).reasons.any { it.contains("INVALID_BOLD_MOVE") })

        val zwsp = controller.send(targetSeat = "S1_BUILDER", message = "ok", boldMove = "hi\u200B")
        assertTrue(zwsp is EgressSendResult.RejectedValidation)
        assertTrue((zwsp as EgressSendResult.RejectedValidation).reasons.any { it.contains("INVALID_BOLD_MOVE") || it.contains("SIGNED_PAYLOAD_INVISIBLE_UNICODE") })

        assertTrue("Invalid sends must never reach transport feed", controller.feed().isEmpty())
    }

    @Test
    fun http_transport_reports_honest_unconfigured_error_without_faking_success() {
        val http = HttpBoardEgressTransport(HttpBoardEgressTransport.EndpointConfig(baseUrl = ""))
        val controller = BoardEgressController(transport = http)

        val result = controller.send(targetSeat = "S6_ORCHESTRATOR", message = "Live probe")
        assertTrue(result is EgressSendResult.TransportError)
        val err = result as EgressSendResult.TransportError
        assertTrue(err.message.contains("OFFLINE_UNCONFIGURED"))
        assertEquals(EgressStatus.FAILED, err.entry.status)
    }
}
