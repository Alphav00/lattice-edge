package dev.lattice.edge.decision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecideReasonTest {
    private val yesNo = DecisionRequest.YesNo("The soil is dry and the leaves droop.", "Does the plant need water?", 0.7f)

    @Test fun prompt_carries_the_answer_the_screen_shows_and_the_facts() {
        val view = DecideView.of(DecisionAnswer.Verdict(true, 0.82f, 0.64f), yesNo, 0.7f)
        val p = DecideReason.prompt(yesNo, view, photoNote = null)
        assertTrue(p.contains("Situation: The soil is dry"))
        assertTrue(p.contains("Question: Does the plant need water?"))
        assertTrue(p.contains("Answer: Yes"))
        assertTrue(p.contains("Do not change it"))
        assertTrue(p.endsWith("write exactly: NONE"))
        assertFalse(p.contains("Photo"))
        assertFalse(p.contains("only a lean"))
    }

    @Test fun prompt_follows_the_threshold_the_screen_uses() {
        val answer = DecisionAnswer.Verdict(true, 0.74f, 0.48f)
        assertTrue(DecideReason.prompt(yesNo, DecideView.of(answer, yesNo, 0.8f), null).contains("Answer: No"))
    }

    @Test fun prompt_lists_options_levels_photo_and_marks_a_lean() {
        val choice = DecisionRequest.Choice("Rain later, 3 km.", linkedMapOf("bus" to "take the bus", "bike" to "bike"))
        val view = DecideView.of(DecisionAnswer.Pick("bus", 0.1f, mapOf("bus" to 0.55f, "bike" to 0.45f), listOf("bus", "bike")), choice)
        val p = DecideReason.prompt(choice, view, photoNote = "A grey sky over a street.")
        assertTrue(p.contains("- bus: take the bus"))
        assertTrue(p.contains("- bike\n"))
        assertTrue(p.contains("Photo (described on this phone): A grey sky"))
        assertTrue(p.contains("only a lean"))
        assertTrue(p.contains("situation or the photo"))
        val score = DecisionRequest.Score("x", listOf("low", "high"))
        assertTrue(DecideReason.prompt(score, DecideView.of(DecideMath.scored(listOf(0.2f, 0.8f)), score), null).contains("2. high"))
    }

    @Test fun prompt_cuts_a_long_situation() {
        val long = DecisionRequest.YesNo("a".repeat(4_000), "q")
        val p = DecideReason.prompt(long, DecideView.of(DecisionAnswer.Verdict(true, 0.9f, 0.8f), long), null)
        assertTrue(p.length < 2_200)
    }

    @Test fun parse_keeps_one_clean_sentence() {
        assertEquals("The soil is dry and the leaves droop.", DecideReason.parse("Reason: the soil is dry and the leaves droop"))
        assertEquals("Rain is due later.", DecideReason.parse("\"Rain is due later.\" It is also 3 km away."))
        assertEquals("It is far.", DecideReason.parse("\n\n  It is far.\nMore text"))
    }

    @Test fun parse_drops_none_empty_long_and_self_talk() {
        assertNull(DecideReason.parse(null))
        assertNull(DecideReason.parse("  "))
        assertNull(DecideReason.parse("NONE"))
        assertNull(DecideReason.parse("none."))
        assertNull(DecideReason.parse("None of the facts support this."))
        assertNull(DecideReason.parse("none: nothing given says so"))
        // A word that only starts with "none" is a real sentence.
        assertEquals("Nonetheless the soil is dry.", DecideReason.parse("Nonetheless the soil is dry."))
        assertNull(DecideReason.parse("x".repeat(DecideReason.MAX_CHARS + 1)))
        assertNull(DecideReason.parse("As an AI language model I cannot know that."))
    }

    @Test fun unsure_shows_under_the_floor_only() {
        assertTrue(DecideView.of(DecisionAnswer.Verdict(true, 0.55f, 0.1f), yesNo, 0.5f).unsure)
        assertEquals(DecideView.UNSURE_NOTE, DecideView.of(DecisionAnswer.Verdict(true, 0.55f, 0.1f), yesNo, 0.5f).unsureNote)
        assertFalse(DecideView.of(DecisionAnswer.Verdict(true, 0.82f, 0.64f), yesNo, 0.7f).unsure)
        assertNull(DecideView.of(DecisionAnswer.Verdict(true, 0.82f, 0.64f), yesNo, 0.7f).unsureNote)
    }
}
