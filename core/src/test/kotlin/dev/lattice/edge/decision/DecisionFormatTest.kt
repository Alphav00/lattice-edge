package dev.lattice.edge.decision

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionFormatTest {
    private fun parse(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun a_pick_lists_options_best_first_with_a_summary() {
        val a = DecisionAnswer.Pick("rest", 0.8234f, mapOf("eat" to 0.1f, "rest" to 0.8234f, "work" to 0.0766f), listOf("rest", "eat"))
        val o = parse(DecisionFormat.toJson(a))
        assertEquals("choice", o.getValue("type").jsonPrimitive.content)
        assertEquals("rest", o.getValue("pick").jsonPrimitive.content)
        assertEquals("0.82", o.getValue("confidence").jsonPrimitive.content)
        assertEquals(listOf("rest", "eat", "work"), o.getValue("ranked").jsonArray.map { it.jsonObject.getValue("key").jsonPrimitive.content })
        assertEquals("Pick rest, confidence 82%. Also plausible: eat.", o.getValue("summary").jsonPrimitive.content)
        assertFalse(o.containsKey("warnings"))
    }

    @Test fun a_verdict_says_yes_or_no_with_the_probability() {
        val o = parse(DecisionFormat.toJson(DecisionAnswer.Verdict(true, 0.871f, 0.7f), listOf("careful")))
        assertEquals("yes_no", o.getValue("type").jsonPrimitive.content)
        assertEquals("yes", o.getValue("answer").jsonPrimitive.content)
        assertEquals("0.87", o.getValue("probability_yes").jsonPrimitive.content)
        assertEquals(listOf("careful"), o.getValue("warnings").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun a_non_finite_number_never_breaks_the_json() {
        val a = DecisionAnswer.Pick("a", Float.NaN, mapOf("a" to Float.POSITIVE_INFINITY), emptyList())
        val text = DecisionFormat.toJson(a)
        assertTrue(text, parse(text).containsKey("pick"))
        assertEquals("0.0", parse(text).getValue("confidence").jsonPrimitive.content)
    }
}
