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

    @Test fun gate_fails_closed_for_external_apps() {
        org.junit.Assert.assertFalse(CoreGatePolicy.allows("com.whatsapp", "dev.lattice.edge"))
    }

    @Test fun self_by_key_then_name() {
        org.junit.Assert.assertTrue(SelfSender.isSelf(false, null, null, null, null))
        org.junit.Assert.assertTrue(SelfSender.isSelf(true, "k1", "Ann", "k1", "Chi"))
        org.junit.Assert.assertFalse(SelfSender.isSelf(true, "k2", "Chi", "k1", "Chi"))
        org.junit.Assert.assertTrue(SelfSender.isSelf(true, null, "Chi", null, "Chi"))
        org.junit.Assert.assertFalse(SelfSender.isSelf(true, null, "Ann", null, "Chi"))
        org.junit.Assert.assertFalse(SelfSender.isSelf(true, null, null, null, null))
    }

    @Test fun six_concurrent_agents_roll_up_into_one_digest_with_single_active_decision() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 1_000_000L
        scheduler.recordUpdate("a1", "Alpha", "PR ready for judge", t0 + 1_000L, AgentLaneState.NEEDS_JUDGE, actionKey = "k1", actionText = "Ship")
        scheduler.recordUpdate("a2", "Beta", "Waiting on review", t0 + 2_000L, AgentLaneState.NEEDS_JUDGE, actionKey = "k2", actionText = "Hold")
        scheduler.recordUpdate("a3", "Gamma", "Need approval", t0 + 3_000L, AgentLaneState.NEEDS_JUDGE, actionKey = "k3", actionText = "Approve")
        scheduler.recordUpdate("a4", "Delta", "Blocked on CI token", t0 + 4_000L, AgentLaneState.BLOCKED)
        scheduler.recordUpdate("a5", "Epsilon", "Compiling module", t0 + 5_000L, AgentLaneState.MOVING)
        val digest = scheduler.recordUpdate("a6", "Zeta", "Idle after merge", t0 + 6_000L, AgentLaneState.QUIET)

        assertEquals(6, digest.totalAgents)
        assertEquals(3, digest.needsJudgeCount)
        assertEquals(1, digest.blockedCount)
        assertEquals(0, digest.stalledCount)
        assertEquals(1, digest.movingCount)
        assertEquals(1, digest.quietCount)
        assertEquals(2, digest.backgroundQueueCount)
        // Only ONE active decision is surfaced; the remaining 2 NEEDS_JUDGE + 1 BLOCKED wait calmly.
        assertEquals("a1", digest.activeDecision?.agentId)
        assertEquals(3, digest.waitingQueueCount)
        assertEquals(listOf("a1", "a2", "a3", "a4", "a5", "a6"), digest.entries.map { it.agentId })
        assertTrue(digest.headline.contains("1 active"))
        assertTrue(digest.headline.contains("3 waiting"))
    }

    @Test fun advancing_after_resolve_promotes_next_critical_path_decision() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 2_000_000L
        scheduler.recordUpdate("b-agent", "Bravo", "Needs call", t0 + 200L, AgentLaneState.NEEDS_JUDGE, actionKey = "kb")
        scheduler.recordUpdate("a-agent", "Alpha", "Older need", t0 + 100L, AgentLaneState.NEEDS_JUDGE, actionKey = "ka")
        scheduler.recordUpdate("c-agent", "Charlie", "Newest need", t0 + 300L, AgentLaneState.NEEDS_JUDGE, actionKey = "kc")

        val initial = scheduler.snapshot(t0 + 500L)
        // First-pinned active item stays stable mid-read so the judge's focus does not jump.
        assertEquals("b-agent", initial.activeDecision?.agentId)
        assertEquals(2, initial.waitingQueueCount)

        // Once resolved, oldest lastMovementAtMs wins (anti-starvation: a-agent before c-agent).
        val afterFirst = scheduler.resolveActiveDecision(t0 + 600L)
        assertEquals("a-agent", afterFirst.activeDecision?.agentId)
        assertEquals(1, afterFirst.waitingQueueCount)

        val afterSecond = scheduler.acknowledge("a-agent", t0 + 700L)
        assertEquals("c-agent", afterSecond.activeDecision?.agentId)
        assertEquals(0, afterSecond.waitingQueueCount)

        val afterThird = scheduler.resolveActiveDecision(t0 + 800L)
        assertEquals(null, afterThird.activeDecision)
        assertEquals(0, afterThird.waitingQueueCount)
        assertEquals(3, afterThird.quietCount)
    }

    @Test fun stall_detection_flags_zero_movement_even_when_duplicate_pings_arrive() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 10_000L)
        val t0 = 50_000L
        scheduler.recordUpdate("staller", "StallBot", "Still waiting", t0, AgentLaneState.MOVING)
        // Duplicate pings advance lastUpdateAtMs and burstCount, NOT lastMovementAtMs.
        scheduler.recordUpdate("staller", "StallBot", "  still waiting  ", t0 + 5_000L, AgentLaneState.MOVING)
        val afterThreshold = scheduler.recordUpdate("staller", "StallBot", "Still waiting", t0 + 11_000L, AgentLaneState.MOVING)

        val entry = afterThreshold.entries.single()
        assertEquals(AgentLaneState.STALLED, entry.effectiveState)
        assertEquals(1, afterThreshold.stalledCount)
        assertEquals(0, afterThreshold.movingCount)
        assertEquals(t0, entry.lastMovementAtMs)
        assertEquals(t0 + 11_000L, entry.lastUpdateAtMs)
        assertEquals(11_000L, entry.staleForMs)
        assertEquals(3, entry.burstCount)
        assertEquals(2, afterThreshold.deduplicatedPings)
        assertTrue(afterThreshold.headline.contains("1 stalled"))
    }

    @Test fun burst_deduplication_and_deterministic_priority_tie_breaking() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 10_000L
        // Exact same timestamp: higher burst count wins; equal burst count breaks by agentId.
        scheduler.recordUpdate("z-agent", "Z", "ping 1", t0, AgentLaneState.NEEDS_JUDGE)
        scheduler.recordUpdate("m-agent", "M", "ping 1", t0, AgentLaneState.NEEDS_JUDGE)
        scheduler.recordUpdate("a-agent", "A", "ping 1", t0, AgentLaneState.NEEDS_JUDGE)
        scheduler.recordUpdate("z-agent", "Z", "ping 1", t0, AgentLaneState.NEEDS_JUDGE)
        // Background noise stays below BLOCKED and STALLED.
        scheduler.recordUpdate("bg-moving", "BG1", "working", t0, AgentLaneState.MOVING)
        scheduler.recordUpdate("bg-quiet", "BG2", "idle", t0, AgentLaneState.QUIET)
        scheduler.recordUpdate("blk", "BLK", "dep missing", t0, AgentLaneState.BLOCKED)

        val digest = scheduler.snapshot(t0 + 1_000L)
        assertEquals(6, digest.totalAgents)
        assertEquals(1, digest.deduplicatedPings)
        assertEquals(listOf("z-agent", "a-agent", "m-agent", "blk", "bg-moving", "bg-quiet"), digest.entries.map { it.agentId })
        assertEquals("z-agent", digest.activeDecision?.agentId)
    }
}
