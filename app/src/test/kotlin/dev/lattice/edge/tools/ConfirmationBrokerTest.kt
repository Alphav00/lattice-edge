package dev.lattice.edge.tools

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
