package dev.lattice.edge.tools

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConfirmationBrokerTest {

    @Test fun pre_approved_bypass_succeeds_without_ui_and_logs_audit_receipt() = runTest {
        val receipts = mutableListOf<AuditReceipt>()
        val broker = ConfirmationBroker(auditSink = { receipts += it })

        val out = broker.confirmWithOutcome(
            tool = "set_timer",
            summary = "Start a 30-second timer",
            sessionId = "s-42",
            preApproved = true,
        )

        assertTrue(out.allowed)
        assertEquals(ConfirmationStatus.PRE_APPROVED_BYPASS, out.status)
        assertTrue(out.receipt.preApprovedBypass)
        assertEquals("s-42", out.receipt.sessionId)
        assertEquals(1, receipts.size)
        assertEquals(1, broker.auditLog.value.size)
    }

    @Test fun decoupled_rpc_timeout_returns_pending_queued_and_preserves_request() = runTest {
        val broker = ConfirmationBroker(rpcTimeoutMs = 10L, approvalTtlMs = 60_000L, clock = { 1_000L })
        broker.uiVisible(true)

        val first = broker.confirmWithOutcome(
            tool = "open_url",
            summary = "Open https://example.com",
            sessionId = "s-1",
            rpcWaitMs = 5L,
        )
        assertFalse(first.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, first.status)
        assertNotNull(first.requestId)
        assertNotNull(broker.pending.value)
        assertEquals(1, broker.queuedRequests.value.size)

        // Retry deduplication: same key returns same requestId without creating a second pending entry
        val retry = broker.confirmWithOutcome(
            tool = "open_url",
            summary = "Open https://example.com",
            sessionId = "s-1",
            rpcWaitMs = 5L,
        )
        assertEquals(ConfirmationStatus.PENDING_QUEUED, retry.status)
        assertEquals(first.requestId, retry.requestId)
        assertEquals(1, broker.queuedRequests.value.size)

        // Approve asynchronously after RPC returned
        broker.answer(first.requestId!!, true)
        assertNull(broker.pending.value)

        // Session-scoped grant cache hits on next call
        val cached = broker.confirmWithOutcome(
            tool = "open_url",
            summary = "Open https://example.com",
            sessionId = "s-1",
            rpcWaitMs = 5L,
        )
        assertTrue(cached.allowed)
        assertEquals(ConfirmationStatus.CACHED_GRANT, cached.status)
        assertTrue(cached.receipt.cachedGrant)

        // Different session does NOT inherit cached grant
        val otherSession = broker.confirmWithOutcome(
            tool = "open_url",
            summary = "Open https://example.com",
            sessionId = "s-2",
            rpcWaitMs = 5L,
        )
        assertFalse(otherSession.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, otherSession.status)

        // Invalidating s-1 clears its grant cache
        broker.invalidateSession("s-1")
        val afterInvalidate = broker.confirmWithOutcome(
            tool = "open_url",
            summary = "Open https://example.com",
            sessionId = "s-1",
            rpcWaitMs = 5L,
        )
        assertFalse(afterInvalidate.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, afterInvalidate.status)
    }

    @Test fun a_queued_approval_runs_one_call_and_the_next_identical_call_asks_again() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 60_000L, clock = { 1_000L })
        broker.uiVisible(true)
        val first = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, first.status)
        broker.answer(first.requestId!!, true)

        val used = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertTrue(used.allowed)
        assertEquals(ConfirmationStatus.CACHED_GRANT, used.status)

        val again = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertFalse(again.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, again.status)
        assertEquals(1, broker.queuedRequests.value.size)
    }

    @Test fun one_tap_on_a_shared_prompt_lets_only_one_of_two_identical_calls_run() = runTest {
        val broker = ConfirmationBroker()
        broker.uiVisible(true)
        val a = async { broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 10_000L) }
        val b = async { broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 10_000L) }
        runCurrent()
        assertEquals(1, broker.queuedRequests.value.size)
        val shown = broker.pending.value!!
        broker.answer(shown.id, true)
        runCurrent()

        // One of the two ran; the other is asked again with a new prompt.
        val reprompt = broker.pending.value
        assertNotNull(reprompt)
        assertTrue(reprompt!!.id != shown.id)
        broker.answer(reprompt.id, false)
        val outcomes = listOf(a.await(), b.await())
        assertEquals(1, outcomes.count { it.allowed })
        assertEquals(1, outcomes.count { it.status == ConfirmationStatus.DENIED })
    }

    @Test fun an_approval_is_bound_to_the_arguments_not_the_summary() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 60_000L, clock = { 1_000L })
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome(
            "remember", "Save note", "s-1", rpcWaitMs = 5L, arguments = mapOf("note" to "buy milk"),
        )
        broker.answer(asked.requestId!!, true)

        val other = broker.confirmWithOutcome(
            "remember", "Save note", "s-1", rpcWaitMs = 5L, arguments = mapOf("note" to "something else"),
        )
        assertFalse(other.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, other.status)

        val same = broker.confirmWithOutcome(
            "remember", "Save note", "s-1", rpcWaitMs = 5L, arguments = mapOf("note" to "buy milk"),
        )
        assertTrue(same.allowed)
    }

    @Test fun an_unused_queued_approval_lapses_after_the_approval_ttl() = runTest {
        var now = 1_000L
        val broker = ConfirmationBroker(approvalTtlMs = 1_000L, clock = { now })
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        broker.answer(asked.requestId!!, true)
        now += 1_000L
        val late = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertFalse(late.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, late.status)
    }
}
