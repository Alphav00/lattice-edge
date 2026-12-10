package dev.lattice.edge.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallApprovalsTest {
    private val milk = ToolCallApprovals.callKey("s-1", "remember", mapOf("note" to "buy milk"), "Save note: buy milk")

    @Test fun an_approval_is_used_up_by_the_first_matching_call() {
        val approvals = ToolCallApprovals(ttlMs = 1_000L)
        approvals.grant(milk, "s-1", nowMs = 0L)
        assertTrue(approvals.consume(milk, nowMs = 10L))
        assertFalse(approvals.consume(milk, nowMs = 11L))
        assertEquals(0, approvals.size())
    }

    @Test fun a_second_grant_before_use_does_not_add_a_second_approval() {
        val approvals = ToolCallApprovals(ttlMs = 1_000L)
        approvals.grant(milk, "s-1", nowMs = 0L)
        approvals.grant(milk, "s-1", nowMs = 1L)
        assertTrue(approvals.consume(milk, nowMs = 2L))
        assertFalse(approvals.consume(milk, nowMs = 3L))
    }

    @Test fun an_approval_lapses_at_its_ttl() {
        val approvals = ToolCallApprovals(ttlMs = 1_000L)
        approvals.grant(milk, "s-1", nowMs = 0L)
        assertFalse(approvals.consume(milk, nowMs = 1_000L))
        approvals.grant(milk, "s-1", nowMs = 0L)
        approvals.pruneExpired(nowMs = 1_000L)
        assertEquals(0, approvals.size())
    }

    @Test fun revoking_a_session_drops_only_its_approvals() {
        val approvals = ToolCallApprovals(ttlMs = 1_000L)
        val other = ToolCallApprovals.callKey("s-2", "remember", mapOf("note" to "buy milk"), "Save note: buy milk")
        approvals.grant(milk, "s-1", nowMs = 0L)
        approvals.grant(other, "s-2", nowMs = 0L)
        approvals.revokeSession("s-1")
        assertFalse(approvals.consume(milk, nowMs = 1L))
        assertTrue(approvals.consume(other, nowMs = 1L))
    }

    @Test fun the_key_changes_with_session_tool_and_every_argument() {
        val base = ToolCallApprovals.callKey("s-1", "set_timer", mapOf("seconds" to "30", "label" to "tea"), "Start a 30-second timer")
        assertNotEquals(base, ToolCallApprovals.callKey("s-2", "set_timer", mapOf("seconds" to "30", "label" to "tea"), "Start a 30-second timer"))
        assertNotEquals(base, ToolCallApprovals.callKey("s-1", "open_url", mapOf("seconds" to "30", "label" to "tea"), "Start a 30-second timer"))
        assertNotEquals(base, ToolCallApprovals.callKey("s-1", "set_timer", mapOf("seconds" to "31", "label" to "tea"), "Start a 30-second timer"))
        assertNotEquals(base, ToolCallApprovals.callKey("s-1", "set_timer", mapOf("seconds" to "30", "label" to "tea", "x" to "1"), "Start a 30-second timer"))
        assertNotEquals(base, ToolCallApprovals.callKey("s-1", "set_timer", mapOf("seconds" to "30", "label" to null), "Start a 30-second timer"))
        assertNotEquals(base, ToolCallApprovals.callKey("s-1", "set_timer", mapOf("seconds" to "30"), "Start a 30-second timer"))
    }

    @Test fun the_key_ignores_argument_order_and_the_summary_when_arguments_are_given() {
        val a = ToolCallApprovals.callKey("s-1", "set_timer", linkedMapOf("seconds" to "30", "label" to "tea"), "one summary")
        val b = ToolCallApprovals.callKey("s-1", "set_timer", linkedMapOf("label" to "tea", "seconds" to "30"), "another summary")
        assertEquals(a, b)
    }

    @Test fun same_summary_with_different_arguments_gives_different_keys() {
        val a = ToolCallApprovals.callKey("s-1", "remember", mapOf("note" to "buy milk"), "Save note")
        val b = ToolCallApprovals.callKey("s-1", "remember", mapOf("note" to "wire the money"), "Save note")
        assertNotEquals(a, b)
    }

    @Test fun summary_only_keys_never_match_argument_keys_and_delimiters_cannot_be_forged() {
        val bySummary = ToolCallApprovals.callKey("s-1", "memory_purge", null, "Permanently delete 3 memories")
        assertEquals(bySummary, ToolCallApprovals.callKey("s-1", "memory_purge", null, "Permanently delete 3 memories"))
        assertNotEquals(bySummary, ToolCallApprovals.callKey("s-1", "memory_purge", null, "Permanently delete 4 memories"))
        assertNotEquals(bySummary, ToolCallApprovals.callKey("s-1", "memory_purge", mapOf("summary" to "Permanently delete 3 memories"), ""))
        assertNotEquals(
            ToolCallApprovals.callKey("s-1", "remember", mapOf("a" to "1;", "b" to "2"), ""),
            ToolCallApprovals.callKey("s-1", "remember", mapOf("a" to "1", "b" to ";2"), ""),
        )
    }
}
