package dev.lattice.edge.context

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretaryTest {
    @Test fun autonomous_reply_is_labelled_once_and_approved_reply_is_not() {
        assertEquals("[Auto-reply] Back at 6", SecretaryReplyFormatter.formatForSend(" Back at 6 ", autonomous = true))
        assertEquals("[automated] hi", SecretaryReplyFormatter.formatForSend("[automated] hi", autonomous = true))
        assertEquals("Back at 6", SecretaryReplyFormatter.formatForSend("Back at 6", autonomous = false))
        assertEquals("", SecretaryReplyFormatter.formatForSend("   ", autonomous = true))
        assertTrue(SecretaryReplyFormatter.formatForSend("x".repeat(900), autonomous = true).startsWith("[Auto-reply] "))
        assertEquals(500, SecretaryReplyFormatter.formatForSend("x".repeat(900), autonomous = true).length)
    }

    @Test fun cooldown_blocks_a_second_claim_until_it_expires_or_is_released() {
        val g = ReplyCooldownGate(cooldownMs = 1_000L)
        assertTrue(g.tryAcquire("t", 0L))
        assertFalse(g.tryAcquire("t", 999L))
        assertTrue(g.tryAcquire("t", 1_000L))
        g.release("t")
        assertTrue(g.tryAcquire("t", 1_001L))
        assertTrue(g.tryAcquire("other", 1_001L))
    }

    @Test fun our_own_reply_echoed_back_is_not_a_new_inbound_message() = runTest {
        val s = ThreadContextStore(echoSuppressionTtlMs = 60_000L)
        s.recordOutboundReply("app", "T", "On my way", nowMs = 1_000L)
        // The app reposts the notification with our reply under the user's display name.
        assertFalse(s.upsertMessages("app", "T", listOf(ThreadMessage("Chi", "On my way", 1_200L, false)), nowMs = 1_500L))
        assertEquals(1, s.snapshotEnvelope("app", "T").recentMessages.size)
        // After the echo window the same words from the other person count again.
        assertTrue(s.upsertMessages("app", "T", listOf(ThreadMessage("Ana", "On my way", 90_000L, false)), nowMs = 90_000L))
    }
}
