package dev.lattice.edge.notify

import dev.lattice.edge.context.LocalLlmSession
import dev.lattice.edge.context.ThreadMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test pack (Test 2 - Secretary pipeline, JVM fakes, no device).
 *
 * Uses [SecretaryLoop.sessionProvider] and [SecretaryLoop.suggestionPoster] injectable seams
 * to verify incoming notification -> draft suggestion -> suggestion notification posted on JVM.
 */
class SecretaryPipelineRegressionTest {
    @Test
    fun incoming_notification_produces_draft_and_posts_suggestion_notification() = runBlocking {
        val pkg = "com.example.messaging"
        val key = "thread_regression_secretary_001"
        val sender = "Maya"
        val inboundText = "Can you review the build before 5pm?"
        val nowMs = 1_798_491_357_000L
        val postedSuggestions = mutableListOf<String>()

        SecretaryLoop.resetTestHooks()
        SecretaryLoop.mode = dev.lattice.edge.context.SecretaryDeliveryMode.REQUIRE_USER_TAP
        SecretaryLoop.sessionProvider = {
            object : LocalLlmSession {
                override suspend fun generate(system: String, user: String): String =
                    """{"reply_chips":["On it","Will check soon"],"action":"NONE","action_payload":"","auto_reply_draft":"On it, I will review the build before 5pm.","digest_summary":"Maya asked for a build review before 5pm.","escalate_to_swarm":false,"swarm_task":""}"""
            }
        }
        SecretaryLoop.suggestionPoster = { _, _, draftText ->
            postedSuggestions.add(draftText)
        }
        try {
            val accepted = Threads.store.upsertMessages(
                pkg,
                key,
                listOf(ThreadMessage(sender, inboundText, nowMs, isSelf = false)),
            )
            assertTrue("Expected fake incoming notification message to be accepted by Threads.store", accepted)

            val produced = SecretaryLoop.draftAndPost(pkg = pkg, key = key, title = sender, ctx = null, nowMs = nowMs)
            assertNotNull("Expected draftAndPost to return a JudgeDigest", produced)

            val digest = SecretaryLoop.currentDigest(nowMs)
            val active = digest.activeDecision
            assertNotNull(
                "Expected SecretaryLoop to produce a draft suggestion decision for incoming notification",
                active,
            )
            assertTrue("Expected draft suggestion to require judge action", active!!.effectiveState == dev.lattice.edge.context.AgentLaneState.NEEDS_JUDGE)
            val draftText = active.actionText?.trim().orEmpty()
            assertTrue("Expected non-empty drafted reply suggestion", draftText.isNotEmpty())
            assertTrue("Expected suggestion notification to be posted", postedSuggestions.isNotEmpty())
            assertFalse(
                "Expected suggestion draft to differ from raw inbound text",
                draftText.equals(inboundText, ignoreCase = true),
            )
        } finally {
            SecretaryLoop.resetTestHooks()
        }
    }
}
