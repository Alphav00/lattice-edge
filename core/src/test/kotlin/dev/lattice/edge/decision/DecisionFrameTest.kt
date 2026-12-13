package dev.lattice.edge.decision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionFrameTest {
    private val now = 1_700_000_000_000L
    private val choice = DecisionRequest.Choice(
        "I have 20 minutes before a meeting and I skipped lunch.",
        linkedMapOf(
            "eat" to "grab a quick snack or a sandwich now",
            "work" to "keep working on the report",
            "rest" to "close my eyes or take a short nap",
        ),
    )
    private val pick = DecisionAnswer.Pick(
        key = "eat",
        confidence = 0.44f,
        probabilities = mapOf("eat" to 0.58f, "work" to 0.42f, "rest" to 0.11f),
        plausible = listOf("eat", "work"),
    )

    @Test fun a_choice_run_becomes_a_short_frame() {
        val frame = DecisionFrame.from(choice, pick, now)!!
        val text = frame.render(now)!!
        assertTrue(text, text.contains("Goal: I have 20 minutes"))
        assertTrue(text, text.contains("eat: grab a quick snack"))
        assertTrue(text, text.contains("score 58%"))
        assertTrue(text, text.contains("Must: not recorded"))
        assertTrue(text, text.contains("Outcome: not recorded"))
        assertTrue(text, text.length <= DecisionFrame.MAX_RENDER_CHARS)
    }

    @Test fun a_frame_survives_a_round_trip() {
        val frame = DecisionFrame.from(choice, pick, now)!!
        assertEquals(frame, DecisionFrame.decode(frame.encode()))
    }

    @Test fun a_stale_or_closed_frame_is_not_shown() {
        val frame = DecisionFrame.from(choice, pick, now)!!
        assertNull(frame.render(now + DecisionFrame.TTL_MS + 1))
        assertNull(frame.copy(outcome = "bus").render(now))
        assertNull(DecisionFrame.decode(frame.copy(expiresAt = frame.createdAt).encode()))
    }

    @Test fun unrelated_text_does_not_pull_the_frame_in() {
        val frame = DecisionFrame.from(choice, pick, now)!!
        assertTrue(frame.relevantTo("Should I eat before the meeting?"))
        assertFalse(frame.relevantTo("Write a poem about the sea"))
    }

    @Test fun bad_json_is_ignored() {
        assertNull(DecisionFrame.decode(null))
        assertNull(DecisionFrame.decode("  "))
        assertNull(DecisionFrame.decode("{\"goal\":"))
    }

    @Test fun long_fields_are_cut_and_stay_on_one_line() {
        val long = DecisionRequest.Choice("x".repeat(2_000) + "\nsecond line", mapOf("a" to "y".repeat(500), "b" to "short"))
        val frame = DecisionFrame.from(long, DecisionAnswer.Pick("a", 0.5f, mapOf("a" to 0.7f, "b" to 0.3f), emptyList()), now)!!
        assertTrue(frame.goal.length <= DecisionFrame.MAX_GOAL_CHARS)
        assertFalse(frame.goal.contains('\n'))
        assertTrue(frame.options.first().length <= DecisionFrame.MAX_PICK_CHARS + 2 + DecisionFrame.MAX_OPTION_CHARS)
        assertTrue(frame.render(now)!!.length <= DecisionFrame.MAX_RENDER_CHARS)
    }
}
