package dev.lattice.edge.decision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionArgsTest {
    private fun ok(args: Map<String, String?>): DecisionRequest {
        val parsed = DecisionArgs.parse(args)
        assertTrue("expected Ok for $args but got $parsed", parsed is DecisionArgs.Parsed.Ok)
        return (parsed as DecisionArgs.Parsed.Ok).request
    }

    private fun bad(args: Map<String, String?>): String {
        val parsed = DecisionArgs.parse(args)
        assertTrue("expected Bad for $args but got $parsed", parsed is DecisionArgs.Parsed.Bad)
        return (parsed as DecisionArgs.Parsed.Bad).message
    }

    @Test fun lines_of_key_and_description_become_a_choice() {
        val r = ok(mapOf("situation" to "  Tired and hungry.  ", "options" to "eat: have a snack, food\nrest: nap, sleep")) as DecisionRequest.Choice
        assertEquals("Tired and hungry.", r.situation)
        assertEquals(linkedMapOf("eat" to "have a snack, food", "rest" to "nap, sleep"), r.options)
        assertEquals(listOf("eat", "rest"), r.options.keys.toList())
    }

    @Test fun bullets_and_numbers_are_dropped_from_lines() {
        val r = ok(mapOf("situation" to "s", "options" to "- a: first thing\n2. b: second thing\n* c: third")) as DecisionRequest.Choice
        assertEquals(listOf("a", "b", "c"), r.options.keys.toList())
    }

    @Test fun a_json_object_of_key_to_meaning_is_read() {
        val r = ok(mapOf("situation" to "s", "options" to """{"stay":"keep the job","go":"resign now"}""")) as DecisionRequest.Choice
        assertEquals(mapOf("stay" to "keep the job", "go" to "resign now"), r.options)
    }

    @Test fun a_json_array_of_strings_uses_each_as_key_and_meaning() {
        val r = ok(mapOf("situation" to "s", "options" to """["wait","act"]""")) as DecisionRequest.Choice
        assertEquals(mapOf("wait" to "wait", "act" to "act"), r.options)
    }

    @Test fun one_line_with_semicolons_is_split() {
        val r = ok(mapOf("situation" to "s", "options" to "a: go; b: stay")) as DecisionRequest.Choice
        assertEquals(listOf("a", "b"), r.options.keys.toList())
    }

    @Test fun a_question_becomes_a_yes_no() {
        val r = ok(mapOf("situation" to "s", "question" to "The customer wants a refund.")) as DecisionRequest.YesNo
        assertEquals("The customer wants a refund.", r.condition)
    }

    @Test fun missing_or_conflicting_input_is_refused_in_words() {
        assertTrue(bad(mapOf("options" to "a: x\nb: y")).contains("situation"))
        assertTrue(bad(mapOf("situation" to "s")).contains("options"))
        assertTrue(bad(mapOf("situation" to "s", "options" to "a: x\nb: y", "question" to "q")).contains("not both"))
    }

    @Test fun option_counts_and_keys_are_checked() {
        assertTrue(bad(mapOf("situation" to "s", "options" to "only: one")).contains("at least"))
        val many = (1..13).joinToString("\n") { "k$it: thing $it" }
        assertTrue(bad(mapOf("situation" to "s", "options" to many)).contains("At most"))
        assertTrue(bad(mapOf("situation" to "s", "options" to "A: x\na: y")).contains("twice"))
        assertTrue(bad(mapOf("situation" to "s", "options" to "${"k".repeat(81)}: x\nb: y")).contains("longer than"))
        assertTrue(bad(mapOf("situation" to "s", "options" to "{not json")).isNotBlank())
    }

    @Test fun long_text_is_cut_to_the_limits() {
        val r = ok(
            mapOf("situation" to "x".repeat(5_000), "options" to "a: ${"d".repeat(400)}\nb: y"),
        ) as DecisionRequest.Choice
        assertEquals(DecisionArgs.MAX_SITUATION_CHARS, r.situation.length)
        assertEquals(DecisionArgs.MAX_DESCRIPTION_CHARS, r.options.getValue("a").length)
    }

    @Test fun bare_options_and_negated_conditions_get_a_warning_but_still_run() {
        val bareOpts = ok(mapOf("situation" to "s", "options" to "option_1: Option 1\nb: a real description with words")) as DecisionRequest.Choice
        assertEquals(1, DecisionArgs.warnings(bareOpts).size)
        assertTrue(DecisionArgs.warnings(bareOpts)[0].contains("option_1"))
        val noDesc = ok(mapOf("situation" to "s", "options" to """["wait","act"]""")) as DecisionRequest.Choice
        assertEquals(1, DecisionArgs.warnings(noDesc).size)
        val rich = ok(mapOf("situation" to "s", "options" to "a: first real description\nb: second real description")) as DecisionRequest.Choice
        assertTrue(DecisionArgs.warnings(rich).isEmpty())

        val negated = ok(mapOf("situation" to "s", "question" to "The user does NOT want to opt out.")) as DecisionRequest.YesNo
        assertEquals(1, DecisionArgs.warnings(negated).size)
        val unless = ok(mapOf("situation" to "s", "question" to "Approve unless it is a download.")) as DecisionRequest.YesNo
        assertEquals(1, DecisionArgs.warnings(unless).size)
        val clean = ok(mapOf("situation" to "s", "question" to "The customer holds an active Premium subscription.")) as DecisionRequest.YesNo
        assertTrue(DecisionArgs.warnings(clean).isEmpty())
    }
}
