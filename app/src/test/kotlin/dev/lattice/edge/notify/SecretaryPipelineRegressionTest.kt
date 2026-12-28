package dev.lattice.edge.notify

import dev.lattice.edge.context.ThreadMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test pack (Test 2 - Secretary pipeline, JVM fakes, no device).
 *
 * Expected state on landing:
 * - FAILS against a54e9fd3 because SecretaryLoop.onNewMessage hardcodes
 *   app.graph.gemma and NotificationManagerCompat.from(ctx).notify(...) with no
 *   JVM-injectable fake LLM session or suggestion-notification poster seam.
 */
class SecretaryPipelineRegressionTest {
    @Test
    fun incoming_notification_produces_draft_and_posts_suggestion_notification() {
        val pkg = "com.example.messaging"
        val key = "thread_regression_secretary_001"
        val sender = "Maya"
        val inboundText = "Can you review the build before 5pm?"
        val nowMs = 1_798_491_357_000L
        val postedSuggestions = mutableListOf<String>()

        val accepted = Threads.store.upsertMessages(
            pkg,
            key,
            listOf(ThreadMessage(sender, inboundText, nowMs, isSelf = false)),
        )
        assertTrue("Expected fake incoming notification message to be accepted by Threads.store", accepted)

        val digest = SecretaryLoop.currentDigest(nowMs)
        val active = digest.activeDecision
        assertNotNull(
            "Expected SecretaryLoop to produce a draft suggestion decision for incoming notification " +
                "without requiring a real device or app.graph.gemma (missing JVM fake LLM/poster seam)",
            active,
        )
        assertTrue("Expected draft suggestion to require judge action", active!!.needsJudgeAction)
        val draftText = active.actionText?.trim().orEmpty()
        assertTrue("Expected non-empty drafted reply suggestion", draftText.isNotEmpty())
        assertTrue("Expected suggestion notification to be posted", postedSuggestions.isNotEmpty())
        assertFalse(
            "Expected suggestion draft to differ from raw inbound text",
            draftText.equals(inboundText, ignoreCase = true),
        )
    }
}
