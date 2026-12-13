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
    private val trip = DecisionRequest.Choice(
        "Get to the station by 08:45 with a small bag.",
        linkedMapOf(
            "taxi" to "door to door, costs 24 EUR",
            "bus" to "leaves every 10 minutes, costs 3 EUR",
        ),
    )
    private val tripPick = DecisionAnswer.Pick(
        key = "taxi",
        confidence = 0.4f,
        probabilities = mapOf("taxi" to 0.6f, "bus" to 0.4f),
        plausible = listOf("taxi", "bus"),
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
        assertNull(frame.copy(outcome = "bus", closedAt = now).render(now))
        assertNull(DecisionFrame.decode(frame.copy(expiresAt = frame.createdAt).encode()))
    }

    @Test fun one_common_word_does_not_pull_the_frame_in() {
        val frame = DecisionFrame.from(choice, pick, now)!!
        assertFalse("meeting alone", frame.relevantTo("Team meeting notes"))
        assertFalse("work alone", frame.relevantTo("Work starts at nine"))
        assertFalse("time alone", frame.relevantTo("I have no time today"))
        assertFalse("unrelated", frame.relevantTo("Write a poem about the sea"))
        assertFalse("one description word", frame.relevantTo("That was quick"))
    }

    @Test fun a_related_message_pulls_the_frame_in() {
        val frame = DecisionFrame.from(choice, pick, now)!!
        assertTrue("an option word", frame.relevantTo("Should I eat before the meeting?"))
        assertTrue("two goal words", frame.relevantTo("I skipped lunch"))
        assertTrue("two option details", frame.relevantTo("Grab a snack or a sandwich"))
        assertFalse("one option detail", frame.relevantTo("The report is due at noon"))
    }

    @Test fun an_option_word_alone_is_enough() {
        val frame = DecisionFrame.from(trip, tripPick, now)!!
        assertTrue(frame.relevantTo("Call a taxi"))
        assertTrue(frame.relevantTo("Take the bus"))
        assertFalse(frame.relevantTo("The station is far"))
        assertFalse(frame.relevantTo("I need to go home"))
    }

    @Test fun cloud_consent_is_off_until_it_is_given() {
        val frame = DecisionFrame.open("Pick a lunch place", now = now)!!
        assertFalse(frame.cloudOk)
        assertTrue(frame.withCloudOk(true).cloudOk)
    }

    @Test fun open_and_close_record_the_outcome() {
        val frame = DecisionFrame.open(
            goal = "Choose the route to the station",
            must = listOf("arrive by 08:45"),
            options = listOf("taxi: 24 EUR", "bus: 3 EUR"),
            now = now,
        )!!
        assertTrue(frame.isOpen)
        assertNull(frame.pick)
        val closed = frame.close("took the bus", now + 1_000)
        assertEquals("took the bus", closed.outcome)
        assertEquals(now + 1_000, closed.closedAt)
        assertNull(closed.render(now + 1_000))
    }

    @Test fun a_blank_goal_makes_no_frame() {
        assertNull(DecisionFrame.open("   ", now = now))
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
        val text = frame.render(now)!!
        assertTrue(text.length <= DecisionFrame.MAX_RENDER_CHARS)
        assertTrue(text, text.contains("Outcome:"))
        assertTrue(text, text.endsWith("Do not repeat it unprompted."))
    }
}
