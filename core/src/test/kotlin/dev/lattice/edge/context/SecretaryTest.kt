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

    @Test fun gate_refuses_own_app_and_blank() {
        org.junit.Assert.assertFalse(CoreGatePolicy.allows("dev.lattice.edge", "dev.lattice.edge"))
        org.junit.Assert.assertFalse(CoreGatePolicy.allows("", "dev.lattice.edge"))
    }

    @Test fun gate_follows_screen_rules_switch() {
        val before = dev.lattice.edge.router.PrivacyFilter.SCREEN_RULES_OFF
        try {
            dev.lattice.edge.router.PrivacyFilter.setScreenRulesOffForLab(true)
            org.junit.Assert.assertTrue(CoreGatePolicy.allows("com.whatsapp", "dev.lattice.edge"))
            dev.lattice.edge.router.PrivacyFilter.setScreenRulesOffForLab(false)
            org.junit.Assert.assertFalse(CoreGatePolicy.allows("com.whatsapp", "dev.lattice.edge"))
        } finally { dev.lattice.edge.router.PrivacyFilter.setScreenRulesOffForLab(before) }
    }

    @Test fun self_by_key_then_name() {
        org.junit.Assert.assertTrue(SelfSender.isSelf(false, null, null, null, null))
        org.junit.Assert.assertTrue(SelfSender.isSelf(true, "k1", "Ann", "k1", "Chi"))
        org.junit.Assert.assertFalse(SelfSender.isSelf(true, "k2", "Chi", "k1", "Chi"))
        org.junit.Assert.assertTrue(SelfSender.isSelf(true, null, "Chi", null, "Chi"))
        org.junit.Assert.assertFalse(SelfSender.isSelf(true, null, "Ann", null, "Chi"))
        org.junit.Assert.assertFalse(SelfSender.isSelf(true, null, null, null, null))
    }
}
