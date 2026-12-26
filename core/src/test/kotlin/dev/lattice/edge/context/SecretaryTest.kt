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
        CoreGatePolicy.clearEnabledPackages()
        org.junit.Assert.assertFalse(CoreGatePolicy.allows("dev.lattice.edge", "dev.lattice.edge"))
        assertEquals(GateDecision.OWN_APP, CoreGatePolicy.evaluate("dev.lattice.edge", "dev.lattice.edge"))
        org.junit.Assert.assertFalse(CoreGatePolicy.allows("", "dev.lattice.edge"))
        assertEquals(GateDecision.BLANK_PACKAGE, CoreGatePolicy.evaluate("", "dev.lattice.edge"))
    }

    @Test fun gate_fails_closed_for_external_apps_until_explicitly_allowlisted() {
        CoreGatePolicy.clearEnabledPackages()
        org.junit.Assert.assertFalse(CoreGatePolicy.allows("com.whatsapp", "dev.lattice.edge"))
        assertEquals(GateDecision.NOT_ALLOWLISTED, CoreGatePolicy.evaluate("com.whatsapp", "dev.lattice.edge"))

        CoreGatePolicy.enablePackage("com.whatsapp")
        assertTrue(CoreGatePolicy.allows("com.whatsapp", "dev.lattice.edge"))
        assertEquals(GateDecision.ALLOWED, CoreGatePolicy.evaluate("com.whatsapp", "dev.lattice.edge"))

        CoreGatePolicy.disablePackage("com.whatsapp")
        assertFalse(CoreGatePolicy.allows("com.whatsapp", "dev.lattice.edge"))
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
        assertTrue(digest.headline.contains("1 ready"))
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
        assertTrue(afterThreshold.headline.contains("1 stuck"))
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

    @Test fun rt1_p0_blocker_preempts_lower_tier_pin_without_dropping_it() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 100_000L
        scheduler.recordUpdate("cosmetic", "Cosmetic", "Typo review", t0, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P3_INFO)
        // Equal/lower tier arriving mid-read MUST NOT preempt the pin (anti-thrash).
        val noPreempt = scheduler.recordUpdate("normal-pr", "Normal", "Standard PR", t0 + 1_000L, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P2_REVIEW)
        assertEquals("cosmetic", noPreempt.activeDecision?.agentId)
        assertEquals(null, noPreempt.preemptedPreviousAgentId)

        // P0 blocker MUST preempt immediately while keeping cosmetic in the waiting queue.
        val preempted = scheduler.recordUpdate("outage-p0", "Outage", "Deploy broken", t0 + 2_000L, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P0_BLOCKER, downstreamBlockedCount = 4)
        assertEquals("outage-p0", preempted.activeDecision?.agentId)
        assertEquals("cosmetic", preempted.preemptedPreviousAgentId)
        assertEquals(2, preempted.waitingQueueCount)
        assertTrue(preempted.headline.contains("jumped ahead of cosmetic"))
    }

    @Test fun rt2_spinning_string_churn_cannot_mask_a_stall_when_progress_token_is_unchanged() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 10_000L)
        val t0 = 50_000L
        scheduler.recordUpdate("spinner", "LoopBot", "Running step 1", t0, AgentLaneState.MOVING, progressToken = "sha-abc")
        // Adversarial text churn with identical milestone token MUST NOT reset lastMovementAtMs.
        for (i in 2..15) {
            scheduler.recordUpdate("spinner", "LoopBot", "Running step $i", t0 + i * 1_000L, AgentLaneState.MOVING, progressToken = "sha-abc")
        }
        val stalled = scheduler.snapshot(t0 + 15_000L)
        val entry = stalled.entries.single()
        assertEquals(AgentLaneState.STALLED, entry.effectiveState)
        assertEquals(t0, entry.lastMovementAtMs)
        assertEquals(15_000L, entry.staleForMs)
        assertEquals(15, entry.burstCount)

        // A genuinely new progress token resets movement and clears STALLED.
        val recovered = scheduler.recordUpdate("spinner", "LoopBot", "Tests green", t0 + 20_000L, AgentLaneState.MOVING, progressToken = "sha-def")
        assertEquals(AgentLaneState.MOVING, recovered.entries.single().effectiveState)
        assertEquals(t0 + 20_000L, recovered.entries.single().lastMovementAtMs)
    }

    @Test fun rt3_blast_radius_outranks_older_isolated_agent_and_tags_waiting_summary() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 200_000L
        scheduler.recordUpdate("iso-old", "Isolated", "Old solo task", t0, AgentLaneState.BLOCKED, downstreamBlockedCount = 0)
        scheduler.recordUpdate("hub-new", "HubToken", "Token freezes 5 lanes", t0 + 5_000L, AgentLaneState.BLOCKED, downstreamBlockedCount = 5)

        val digest = scheduler.snapshot(t0 + 6_000L)
        assertEquals(listOf("hub-new", "iso-old"), digest.entries.map { it.agentId })
        assertTrue(digest.waitingQueueSummary.first().contains("blocks 5 tasks"))
    }

    @Test fun rt4_eviction_storm_drops_quiet_noise_and_preserves_all_critical_lanes() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 10_000L, maxTrackedAgents = 64)
        val t0 = 300_000L
        // 6 critical lanes inserted first (oldest LRU positions).
        scheduler.recordUpdate("crit-judge", "J1", "Need P0 call", t0, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P0_BLOCKER)
        scheduler.recordUpdate("crit-block", "B1", "Blocked CI", t0, AgentLaneState.BLOCKED, downstreamBlockedCount = 3)
        scheduler.recordUpdate("crit-stall", "S1", "No movement", t0, AgentLaneState.MOVING)
        scheduler.recordUpdate("crit-judge2", "J2", "Need P1 call", t0, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P1_SHIP)
        scheduler.recordUpdate("crit-block2", "B2", "Blocked dep", t0, AgentLaneState.BLOCKED, downstreamBlockedCount = 1)
        scheduler.recordUpdate("crit-stall2", "S2", "No movement 2", t0, AgentLaneState.MOVING)

        // Flood with 64 QUIET noise agents (total 70 > cap 64) after stall threshold has passed.
        val afterStorm = t0 + 20_000L
        for (i in 1..64) {
            scheduler.recordUpdate("quiet-$i", "Q$i", "idle noise $i", afterStorm, AgentLaneState.QUIET)
        }

        val digest = scheduler.snapshot(afterStorm)
        assertEquals(64, digest.totalAgents)
        val survivingIds = digest.entries.map { it.agentId }.toSet()
        for (id in listOf("crit-judge", "crit-block", "crit-stall", "crit-judge2", "crit-block2", "crit-stall2")) {
            assertTrue("Expected critical lane $id to survive eviction storm", survivingIds.contains(id))
        }
        assertEquals(6, digest.waitingQueueCount + (if (digest.activeDecision != null) 1 else 0))
    }

    @Test fun rt5_closed_batch_window_holds_p2_and_allows_p0_plus_defer_snooze() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 400_000L
        scheduler.recordUpdate("review-p2", "Review", "PR needs look", t0, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P2_REVIEW)

        // Closed deep-work batch window holds P2 calmly off active focus.
        val closedDigest = scheduler.snapshot(t0 + 1_000L, judgeWindowOpen = false)
        assertEquals(null, closedDigest.activeDecision)
        assertEquals(1, closedDigest.waitingQueueCount)

        // P0 breaks through even when batch window is closed.
        val p0Break = scheduler.recordUpdate("p0-fire", "Fire", "Prod down", t0 + 2_000L, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P0_BLOCKER, judgeWindowOpen = false)
        assertEquals("p0-fire", p0Break.activeDecision?.agentId)

        // Deferring P0 snoozes it until expiry without deleting it.
        val deferred = scheduler.defer("p0-fire", nowMs = t0 + 3_000L, deferMs = 10_000L, judgeWindowOpen = true)
        assertEquals(1, deferred.deferredCount)
        assertEquals("review-p2", deferred.activeDecision?.agentId)

        // Once snooze expires, P0 re-enters eligible queue and preempts P2 again.
        val expired = scheduler.snapshot(t0 + 13_000L, judgeWindowOpen = true)
        assertEquals(0, expired.deferredCount)
        assertEquals("p0-fire", expired.activeDecision?.agentId)
    }

    @Test fun bounded_reply_cache_protects_active_key_from_lru_eviction() {
        var activeKey: String? = "active-draft"
        val cache = BoundedReplyCache<String>(maxEntries = 64) { activeKey }
        cache.put("active-draft", "handle-active")
        // Flood with 80 other keys without touching active-draft.
        for (i in 1..80) {
            cache.put("other-$i", "handle-$i")
        }
        assertEquals(64, cache.size())
        assertTrue(cache.containsKey("active-draft"))
        assertEquals("handle-active", cache.get("active-draft"))
        // Oldest unprotected entry was evicted first.
        assertFalse(cache.containsKey("other-1"))
    }

    @Test fun send_failure_keeps_slot_active_and_returns_notice_while_success_advances() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 500_000L
        scheduler.recordUpdate("first", "First", "Draft 1", t0, AgentLaneState.NEEDS_JUDGE, actionKey = "first")
        scheduler.recordUpdate("second", "Second", "Draft 2", t0 + 1_000L, AgentLaneState.NEEDS_JUDGE, actionKey = "second")

        val failed = JudgeActionCoordinator.onSendAttempt(scheduler, "first", sendSucceeded = false, nowMs = t0 + 2_000L)
        assertFalse(failed.sent)
        assertFalse(failed.acknowledged)
        assertEquals("first", failed.digest.activeDecision?.agentId)
        assertTrue(!failed.failureNotice.isNullOrBlank())

        val succeeded = JudgeActionCoordinator.onSendAttempt(scheduler, "first", sendSucceeded = true, nowMs = t0 + 3_000L)
        assertTrue(succeeded.sent)
        assertTrue(succeeded.acknowledged)
        assertEquals(null, succeeded.failureNotice)
        assertEquals("second", succeeded.digest.activeDecision?.agentId)
    }

    @Test fun defer_skip_and_swipe_dismiss_transition_queue_cleanly() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 600_000L
        scheduler.recordUpdate("a", "Alpha", "Ask A", t0, AgentLaneState.NEEDS_JUDGE)
        scheduler.recordUpdate("b", "Beta", "Ask B", t0 + 1_000L, AgentLaneState.NEEDS_JUDGE)
        scheduler.recordUpdate("c", "Gamma", "Ask C", t0 + 2_000L, AgentLaneState.NEEDS_JUDGE)

        val deferred = JudgeActionCoordinator.onDefer(scheduler, "a", nowMs = t0 + 3_000L)
        assertTrue(deferred.deferred)
        assertEquals("b", deferred.digest.activeDecision?.agentId)

        val skipped = JudgeActionCoordinator.onSkip(scheduler, "b", nowMs = t0 + 4_000L)
        assertTrue(skipped.acknowledged)
        assertEquals("c", skipped.digest.activeDecision?.agentId)

        val dismissed = JudgeActionCoordinator.onSwipeDismiss(scheduler, "c", nowMs = t0 + 5_000L)
        assertTrue(dismissed.deferred)
        assertEquals(null, dismissed.digest.activeDecision)
        assertEquals(2, dismissed.digest.deferredCount)
    }

    @Test fun waiting_summary_uses_plain_copy_without_raw_tokens_or_60_char_cut() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 700_000L
        val longMsg = "Please confirm sending the updated quarterly timeline to the external partner team before end of day Friday."
        scheduler.recordUpdate("a", "Alpha", "Active", t0, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P0_BLOCKER)
        val d = scheduler.recordUpdate("b", "Beta", longMsg, t0 + 1_000L, AgentLaneState.NEEDS_JUDGE, severity = JudgeSeverity.P1_SHIP, downstreamBlockedCount = 2)
        val line = d.waitingQueueSummary.single()
        assertFalse(line.contains("[NEEDS_JUDGE"))
        assertFalse(line.contains("blocks="))
        assertTrue(line.contains("Beta — needs your tap (high priority, blocks 2 tasks):"))
        assertTrue(line.contains("external partner team"))
    }

    @Test fun mode_defaults_to_secretary_and_cycles_cleanly() {
        val scheduler = JudgeAgentRollupScheduler()
        assertEquals(JudgeAgentMode.SECRETARY, scheduler.currentMode())
        assertEquals(JudgeAgentMode.ADVOCATE, scheduler.cycleMode())
        assertEquals(JudgeAgentMode.AUTOPOETIC, scheduler.cycleMode())
        assertEquals(JudgeAgentMode.SECRETARY, scheduler.cycleMode())
        assertEquals(JudgeAgentMode.ADVOCATE, scheduler.setMode(JudgeAgentMode.ADVOCATE))
        assertEquals(JudgeAgentMode.ADVOCATE, scheduler.currentMode())
    }

    @Test fun secretary_mode_omits_recommendation_while_advocate_attaches_one() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L)
        val t0 = 800_000L
        scheduler.recordUpdate("noise", "Worker Noise", "heartbeat", t0, AgentLaneState.MOVING)
        val secDigest = scheduler.recordUpdate(
            "blocker",
            "Release Gate",
            "Need go/no-go",
            t0 + 1_000L,
            AgentLaneState.NEEDS_JUDGE,
            severity = JudgeSeverity.P0_BLOCKER,
        )
        assertEquals(JudgeAgentMode.SECRETARY, secDigest.mode)
        assertEquals("blocker", secDigest.activeDecision?.agentId)
        assertEquals(null, secDigest.activeDecision?.recommendation)

        scheduler.setMode(JudgeAgentMode.ADVOCATE)
        val advDigest = scheduler.snapshot(t0 + 2_000L, judgeWindowOpen = true)
        assertEquals(JudgeAgentMode.ADVOCATE, advDigest.mode)
        val rec = advDigest.activeDecision?.recommendation
        assertTrue(rec != null)
        assertTrue(rec!!.action.isNotBlank())
        assertTrue(rec.rationale.isNotBlank())
        assertTrue(rec.tradeOff.isNotBlank())
    }

    @Test fun autopoetic_mode_bounds_retries_and_trips_circuit_breaker_to_secretary() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L, maxSelfCorrectRetries = 2)
        val t0 = 900_000L
        scheduler.setMode(JudgeAgentMode.AUTOPOETIC)
        scheduler.recordUpdate("loop", "Stalled Worker", "waiting", t0, AgentLaneState.STALLED)

        val r1 = scheduler.attemptAutopoeticRecovery("loop", t0 + 1_000L, isReversibleLoop = true)
        assertTrue(r1.handledInternally)
        assertFalse(r1.escalatedToJudge)
        assertEquals(1, r1.retryCount)
        assertEquals(JudgeAgentMode.AUTOPOETIC, r1.effectiveModeAfter)

        val r2 = scheduler.attemptAutopoeticRecovery("loop", t0 + 2_000L, isReversibleLoop = true)
        assertTrue(r2.handledInternally)
        assertFalse(r2.escalatedToJudge)
        assertEquals(2, r2.retryCount)
        assertEquals(JudgeAgentMode.AUTOPOETIC, r2.effectiveModeAfter)

        // 3rd attempt exhausts retry cap and trips circuit breaker back to SECRETARY / Judge.
        val r3 = scheduler.attemptAutopoeticRecovery("loop", t0 + 3_000L, isReversibleLoop = true)
        assertFalse(r3.handledInternally)
        assertTrue(r3.escalatedToJudge)
        assertEquals(2, r3.retryCount)
        assertEquals(JudgeAgentMode.SECRETARY, r3.effectiveModeAfter)
        assertEquals(JudgeAgentMode.SECRETARY, scheduler.currentMode())
        assertEquals("loop", r3.digest.activeDecision?.agentId)
    }

    @Test fun autopoetic_mode_refuses_policy_gate_and_non_reversible_actions() {
        val scheduler = JudgeAgentRollupScheduler(stallThresholdMs = 60_000L, maxSelfCorrectRetries = 2)
        val t0 = 950_000L
        scheduler.setMode(JudgeAgentMode.AUTOPOETIC)
        scheduler.recordUpdate("gated", "External Write", "needs approval", t0, AgentLaneState.BLOCKED)

        val gated = scheduler.attemptAutopoeticRecovery("gated", t0 + 1_000L, isReversibleLoop = true, policyGateHit = true)
        assertFalse(gated.handledInternally)
        assertTrue(gated.escalatedToJudge)
        assertEquals(0, gated.retryCount)
        assertEquals(JudgeAgentMode.SECRETARY, gated.effectiveModeAfter)

        scheduler.setMode(JudgeAgentMode.AUTOPOETIC)
        val nonRev = scheduler.attemptAutopoeticRecovery("gated", t0 + 2_000L, isReversibleLoop = false, policyGateHit = false)
        assertFalse(nonRev.handledInternally)
        assertTrue(nonRev.escalatedToJudge)
        assertEquals(0, nonRev.retryCount)
        assertEquals(JudgeAgentMode.SECRETARY, nonRev.effectiveModeAfter)
    }
}
