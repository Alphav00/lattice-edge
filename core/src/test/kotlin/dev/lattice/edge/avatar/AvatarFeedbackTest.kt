package dev.lattice.edge.avatar

import dev.lattice.edge.ime.Macro
import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarFeedbackTest {
    private val rewards = FeedbackRewards()

    @Test fun a_partial_reward_table_falls_back_to_the_defaults() {
        val partial = FeedbackRewards(mapOf(FeedbackKind.KEPT to 2.0))
        assertEquals(2.0, partial.of(FeedbackEvent(FeedbackKind.KEPT, 1, 0, null, null, DwellBucket.UNDER_2S)), 0.0)
        assertEquals(-1.0, partial.of(FeedbackEvent(FeedbackKind.RETRIED, 1, 0, null, null, DwellBucket.UNDER_2S)), 0.0)
    }

    private fun ledger(failed: Boolean = false, sink: (FeedbackEvent) -> Unit = {}) =
        FeedbackLedger(sink).also { it.begin(7, 1_000, failed, RouteTag.LOCAL, Macro.COMPRESS) }

    @Test fun kept_then_close_emits_only_kept() {
        val l = ledger()
        assertEquals(FeedbackKind.KEPT, l.kept(7, 3_000)?.kind)
        assertNull(l.dismissed(7, 4_000))
        assertEquals(listOf(FeedbackKind.KEPT), l.recent().map { it.kind })
    }

    @Test fun pinned_then_close_emits_only_pinned_and_kept_plus_pinned_may_both_fire() {
        val l = ledger()
        assertEquals(FeedbackKind.PINNED, l.pinned(7, 3_000)?.kind)
        assertEquals(FeedbackKind.KEPT, l.kept(7, 3_100)?.kind)
        assertNull(l.dismissed(7, 4_000))
        assertNull(l.kept(7, 4_100))
        assertEquals(listOf(FeedbackKind.PINNED, FeedbackKind.KEPT), l.recent().map { it.kind })
    }

    @Test fun retry_supersedes_dismissed() {
        val l = ledger()
        assertEquals(FeedbackKind.RETRIED, l.retried(7, 3_000)?.kind)
        assertNull(l.dismissed(7, 3_500))
        assertNull(l.retried(7, 3_600))
        assertEquals(1, l.recent().size)
    }

    @Test fun a_plain_close_emits_dismissed_once() {
        val l = ledger()
        assertEquals(FeedbackKind.DISMISSED, l.dismissed(7, 12_000)?.kind)
        assertNull(l.dismissed(7, 13_000))
    }

    @Test fun an_error_answer_emits_nothing() {
        val l = ledger(failed = true)
        assertNull(l.kept(7, 2_000))
        assertNull(l.pinned(7, 2_000))
        assertNull(l.retried(7, 2_000))
        assertNull(l.dismissed(7, 2_000))
        assertTrue(l.recent().isEmpty())
    }

    @Test fun a_stale_answer_is_ignored_and_a_new_answer_starts_fresh() {
        val l = ledger()
        l.kept(7, 2_000)
        l.begin(8, 5_000, false, RouteTag.REMOTE, null)
        assertNull(l.dismissed(7, 6_000))
        val e = l.dismissed(8, 6_000)!!
        assertEquals(8L, e.answerSeq)
        assertEquals(RouteTag.REMOTE, e.route)
        assertNull(e.macro)
    }

    @Test fun events_carry_route_macro_and_dwell_and_reach_the_sink() {
        val seen = mutableListOf<FeedbackEvent>()
        val l = ledger(sink = { seen += it })
        val e = l.dismissed(7, 4_000)!!
        assertEquals(RouteTag.LOCAL, e.route)
        assertEquals(Macro.COMPRESS, e.macro)
        assertEquals(DwellBucket.FROM_2S_TO_10S, e.dwell)
        assertEquals(listOf(e), seen)
    }

    @Test fun dwell_buckets_change_at_two_and_ten_seconds() {
        assertEquals(DwellBucket.UNDER_2S, DwellBucket.of(1_999))
        assertEquals(DwellBucket.FROM_2S_TO_10S, DwellBucket.of(2_000))
        assertEquals(DwellBucket.FROM_2S_TO_10S, DwellBucket.of(10_000))
        assertEquals(DwellBucket.OVER_10S, DwellBucket.of(10_001))
    }

    @Test fun reward_table_and_a_quick_dismissal_counts_zero() {
        fun ev(k: FeedbackKind, d: DwellBucket) = FeedbackEvent(k, 1, 0, null, null, d)
        assertEquals(1.0, rewards.of(ev(FeedbackKind.KEPT, DwellBucket.UNDER_2S)), 0.0)
        assertEquals(1.0, rewards.of(ev(FeedbackKind.PINNED, DwellBucket.OVER_10S)), 0.0)
        assertEquals(-1.0, rewards.of(ev(FeedbackKind.RETRIED, DwellBucket.UNDER_2S)), 0.0)
        assertEquals(-0.5, rewards.of(ev(FeedbackKind.DISMISSED, DwellBucket.FROM_2S_TO_10S)), 0.0)
        assertEquals(-0.5, rewards.of(ev(FeedbackKind.DISMISSED, DwellBucket.OVER_10S)), 0.0)
        assertEquals(0.0, rewards.of(ev(FeedbackKind.DISMISSED, DwellBucket.UNDER_2S)), 0.0)
    }

    @Test fun the_event_type_cannot_hold_text() {
        val text = listOf(String::class.java, CharSequence::class.java)
        val params = FeedbackEvent::class.java.declaredConstructors.flatMap { it.parameterTypes.toList() }
        assertTrue(params.isNotEmpty())
        params.forEach { t -> assertFalse(t.name, text.any { it.isAssignableFrom(t) }) }
        FeedbackEvent::class.java.declaredFields.forEach { f -> assertFalse(f.name, text.any { it.isAssignableFrom(f.type) }) }
    }

    @Test fun neither_the_event_nor_its_log_line_contains_prompt_or_answer_text() {
        val question = "What is the secret launch code for Tuesday"
        val answer = "The launch code is swordfish"
        val l = ledger()
        l.begin(9, 0, false, RouteTag.REMOTE, Macro.AUDIT)
        // The ledger API has no text parameter; the strings below only exist in this test.
        val e = l.dismissed(9, 5_000)!!
        val shown = e.toString() + FeedbackLedger.describe(e)
        assertFalse(shown.contains(question))
        assertFalse(shown.contains(answer))
        assertFalse(shown.contains("swordfish"))
        assertTrue(shown.contains("kind=DISMISSED") && shown.contains("macro=AUDIT"))
    }

    @Test fun the_recent_list_is_bounded() {
        val l = FeedbackLedger()
        repeat(FeedbackLedger.MAX_EVENTS + 50) { i ->
            l.begin(i.toLong(), 0, false, null, null)
            l.kept(i.toLong(), 10)
        }
        assertEquals(FeedbackLedger.MAX_EVENTS, l.recent().size)
        assertEquals(50L, l.recent().first().answerSeq)
    }

    @Test fun route_tag_follows_the_engine_locality_and_never_names_it() {
        EngineId.entries.forEach { e -> assertEquals(if (e.local) RouteTag.LOCAL else RouteTag.REMOTE, RouteTag.of(e)) }
        assertNull(RouteTag.of(null))
    }

    @Test fun a_retry_after_a_new_answer_starts_a_fresh_judgement() {
        val l = ledger()
        assertEquals(FeedbackKind.RETRIED, l.retried(7, 2_000)?.kind)
        l.begin(8, 5_000, false, RouteTag.REMOTE, Macro.COMPRESS)
        assertEquals(FeedbackKind.DISMISSED, l.dismissed(8, 5_500)?.kind)
        assertEquals(0.0, rewards.of(l.recent().last()), 0.0)
        assertNull(l.dismissed(7, 6_000))
    }

    @Test fun dismissed_then_retried_emits_once() {
        val l = ledger()
        assertEquals(FeedbackKind.DISMISSED, l.closed(7, 4_000, userInitiated = true)?.kind)
        assertNull(l.retried(7, 5_000))
        assertEquals(listOf(FeedbackKind.DISMISSED), l.recent().map { it.kind })
    }

    @Test fun a_system_close_emits_nothing_and_blocks_a_later_retry() {
        val l = ledger()
        assertNull(l.closed(7, 4_000, userInitiated = false))
        assertNull(l.closed(7, 5_000, userInitiated = true))
        assertNull(l.retried(7, 6_000))
        assertTrue(l.recent().isEmpty())
    }

    @Test fun retried_then_user_close_emits_only_retried() {
        val l = ledger()
        assertEquals(FeedbackKind.RETRIED, l.retried(7, 2_000)?.kind)
        assertNull(l.closed(7, 3_000, userInitiated = true))
        assertEquals(listOf(FeedbackKind.RETRIED), l.recent().map { it.kind })
    }

    @Test fun engine_watch_skips_the_reply_it_was_queued_behind() {
        val other = EngineId.entries.first()
        val mine = EngineId.entries.last()
        val w = AskEngineWatch(queued = true)
        w.observe(true, other)
        assertNull(w.engine)
        w.observe(false, null)
        w.observe(true, null)
        w.observe(true, mine)
        assertEquals(mine, w.engine)
        w.observe(false, null)
        assertEquals(mine, w.engine)
    }

    @Test fun engine_watch_takes_the_first_engine_when_not_queued() {
        val e = EngineId.entries.first()
        val w = AskEngineWatch(queued = false)
        w.observe(true, e)
        assertEquals(e, w.engine)
    }
}
