package dev.lattice.edge.tools

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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

    @Test fun notification_surface_can_queue_without_ui_and_late_allow_runs_the_next_call() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 60_000L, clock = { 1_000L })
        broker.setExternalConfirmationAvailable(true)
        val first = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertFalse(first.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, first.status)
        assertNotNull(broker.pending.value)

        broker.answer(first.requestId!!, true)
        val used = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertTrue(used.allowed)
        assertEquals(ConfirmationStatus.CACHED_GRANT, used.status)
    }

    @Test fun without_ui_or_notification_surface_a_tool_is_still_refused() = runTest {
        val broker = ConfirmationBroker()
        val out = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertFalse(out.allowed)
        assertEquals(ConfirmationStatus.NO_UI, out.status)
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

    @Test fun a_second_answer_to_the_same_prompt_never_grants_a_spare_run() = runTest {
        // The hook runs inside the first answer, when it reads the clock to record the approval: a
        // second answer for the same prompt and an identical call land there, as they can from
        // another thread or a double tap.
        var hook: (() -> Unit)? = null
        lateinit var broker: ConfirmationBroker
        broker = ConfirmationBroker(approvalTtlMs = 60_000L, clock = {
            val run = hook
            hook = null
            run?.invoke()
            1_000L
        })
        broker.uiVisible(true)
        val outcomes = mutableListOf<ConfirmationOutcome>()
        val asked = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, asked.status)
        hook = {
            broker.answer(asked.requestId!!, true)
            outcomes += runBlocking { broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L) }
        }
        broker.answer(asked.requestId!!, true)
        broker.answer(asked.requestId, true)
        broker.answer(asked.requestId, false)
        repeat(2) { outcomes += broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L) }

        assertEquals(1, outcomes.count { it.allowed })
    }

    @Test fun a_denial_revokes_a_live_approval_for_the_same_call() = runTest {
        var hook: (() -> Unit)? = null
        lateinit var broker: ConfirmationBroker
        broker = ConfirmationBroker(approvalTtlMs = 60_000L, clock = {
            val run = hook
            hook = null
            run?.invoke()
            1_000L
        })
        broker.uiVisible(true)
        val first = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        // While Allow on the first prompt is being recorded, an identical call opens a second prompt.
        var second: ConfirmationOutcome? = null
        hook = { second = runBlocking { broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L) } }
        broker.answer(first.requestId!!, true)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, second!!.status)
        assertTrue(second.requestId != first.requestId)

        // The user denies the same call on the second prompt: the approval from the first goes too.
        broker.answer(second.requestId!!, false)
        val after = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertFalse(after.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, after.status)
    }

    @Test fun a_purge_approval_binds_to_which_records() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 60_000L, clock = { 1_000L })
        broker.uiVisible(true)
        val summary = "Permanently delete 2 deleted or expired memories"
        val asked = broker.confirmWithOutcome(
            "memory_purge", summary, "s-1", rpcWaitMs = 5L, arguments = ToolCallApprovals.idSetArguments(listOf("a", "b")),
        )
        broker.answer(asked.requestId!!, true)

        val others = broker.confirmWithOutcome(
            "memory_purge", summary, "s-1", rpcWaitMs = 5L, arguments = ToolCallApprovals.idSetArguments(listOf("a", "c")),
        )
        assertFalse(others.allowed)
        val same = broker.confirmWithOutcome(
            "memory_purge", summary, "s-1", rpcWaitMs = 5L, arguments = ToolCallApprovals.idSetArguments(listOf("b", "a")),
        )
        assertTrue(same.allowed)
        assertEquals(ConfirmationStatus.CACHED_GRANT, same.status)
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

    @Test fun a_superseded_request_revokes_a_grant_landed_just_before() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 60_000L)
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, asked.status)
        // Allow lands just before supersede
        broker.answer(asked.requestId!!, true)
        broker.supersede(asked.requestId)
        val later = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertFalse(later.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, later.status)
    }

    @Test fun a_superseded_request_grants_nothing_on_a_late_allow() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 1_000L)
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, asked.status)
        broker.supersede(asked.requestId)
        // late tap does nothing
        broker.answer(asked.requestId!!, true)
        val later = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertFalse(later.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, later.status)
    }

    @Test fun a_pending_marker_without_an_id_leaves_no_queued_request_and_no_grant() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 60_000L)
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, asked.status)
        // A grant lands just before the run ends without a usable id.
        broker.answer(asked.requestId!!, true)
        broker.supersede(null)
        assertEquals(0, broker.queuedRequests.value.size)
        assertNull(broker.pending.value)
        // The grant is revoked: the next identical call is not cached.
        val later = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertFalse(later.allowed)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, later.status)
    }

    @Test fun old_recent_call_keys_entries_are_dropped() = runTest {
        var now = 1_000L
        val broker = ConfirmationBroker(approvalTtlMs = 100L, clock = { now })
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        broker.answer(asked.requestId!!, true)
        // Advance beyond the TTL so the entry becomes old.
        now = 1_000L + 200L
        // Trigger a sweep by answering a fresh request.
        val asked2 = broker.confirmWithOutcome("open_url2", "Open https://example.com/2", "s-1", rpcWaitMs = 5L)
        broker.answer(asked2.requestId!!, true)
        val field = broker.javaClass.getDeclaredField("recentCallKeys")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val map = field.get(broker) as Map<Long, Any>
        assertFalse(map.containsKey(asked.requestId))
        assertTrue(map.containsKey(asked2.requestId))
    }

    @Test fun a_swept_link_drops_its_grant_generation_too() = runTest {
        var now = 1_000L
        val broker = ConfirmationBroker(approvalTtlMs = 100L, clock = { now })
        broker.uiVisible(true)
        val asked = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        broker.answer(asked.requestId!!, true)
        val generations = broker.javaClass.getDeclaredField("grantGenerationByKey")
        generations.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val map = generations.get(broker) as MutableMap<String, Long>
        assertEquals(1, map.size)
        now += 200L
        // A fresh confirm triggers pruneExpired, which sweeps the old link and its generation.
        broker.confirmWithOutcome("get_time", "Time", "s-1", rpcWaitMs = 5L)
        assertEquals(0, map.size)
    }

    @Test fun supersede_null_in_one_session_leaves_another_session_live() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 60_000L, clock = { 1_000L })
        broker.uiVisible(true)
        // s-1 has a queued request.
        val s1 = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, s1.status)
        // s-2 has a queued request and a live grant for a different call.
        val s2Queued = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-2", rpcWaitMs = 5L)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, s2Queued.status)
        val s2Grant = broker.confirmWithOutcome("remember", "Save note", "s-2", rpcWaitMs = 5L)
        broker.answer(s2Grant.requestId!!, true)

        broker.supersede(null, "s-1")

        // s-1 is cleared; s-2's queued request and grant stay live.
        assertTrue(broker.queuedRequests.value.none { it.sessionId == "s-1" })
        assertTrue(broker.queuedRequests.value.any { it.id == s2Queued.requestId })
        val s2Used = broker.confirmWithOutcome("remember", "Save note", "s-2", rpcWaitMs = 5L)
        assertTrue(s2Used.allowed)
        assertEquals(ConfirmationStatus.CACHED_GRANT, s2Used.status)
    }

    @Test fun a_stale_supersede_after_a_newer_grant_does_not_revoke_it() = runTest {
        val broker = ConfirmationBroker(approvalTtlMs = 60_000L, clock = { 1_000L })
        broker.uiVisible(true)
        // Call A: ask, allow, then the identical call uses the grant up.
        val a = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        broker.answer(a.requestId!!, true)
        val usedA = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertTrue(usedA.allowed)
        // Call B: identical call asks again and gets a newer grant.
        val b = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertEquals(ConfirmationStatus.PENDING_QUEUED, b.status)
        broker.answer(b.requestId!!, true)
        // Stale supersede for A arrives after B's grant.
        broker.supersede(a.requestId)
        val usedB = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        assertTrue(usedB.allowed)
        assertEquals(ConfirmationStatus.CACHED_GRANT, usedB.status)
    }

    @Test fun the_sweep_drops_an_old_link_and_revokes_nothing_live() = runTest {
        var now = 1_000L
        val broker = ConfirmationBroker(approvalTtlMs = 1_000L, clock = { now })
        broker.uiVisible(true)
        val a = broker.confirmWithOutcome("open_url", "Open https://example.com", "s-1", rpcWaitMs = 5L)
        broker.answer(a.requestId!!, true)
        now = 1_500L
        val b = broker.confirmWithOutcome("remember", "Save note", "s-1", rpcWaitMs = 5L)
        broker.answer(b.requestId!!, true)
        // Move past A's link TTL but keep B's grant live.
        now = 2_200L
        // Any confirm call triggers pruneExpired, which sweeps old links.
        broker.confirmWithOutcome("get_time", "Time", "s-1", rpcWaitMs = 5L)
        // The old link for A is gone, so its supersede revokes nothing live.
        broker.supersede(a.requestId)
        val usedB = broker.confirmWithOutcome("remember", "Save note", "s-1", rpcWaitMs = 5L)
        assertTrue(usedB.allowed)
        assertEquals(ConfirmationStatus.CACHED_GRANT, usedB.status)
    }
}
