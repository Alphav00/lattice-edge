package dev.lattice.edge.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The schema check and flattening the runner applies to both on-device and Open WebUI calls. */
class ToolArgsTest {
    private fun spec(name: String) = LocalTools.spec(name)!!

    private fun args(name: String, json: String): Map<String, String?> =
        (ToolArgs.parse(spec(name), json) as ToolArgs.Parsed.Ok).args

    @Test fun missing_required_argument_is_reported() {
        assertEquals(
            "Invalid arguments for recall: query is required.",
            ToolArgs.validate(spec(LocalTools.RECALL), "{}"),
        )
    }

    @Test fun wrong_type_is_reported() {
        assertEquals(
            "Invalid arguments for recall: query must be a string.",
            ToolArgs.validate(spec(LocalTools.RECALL), """{"query":3}"""),
        )
    }

    @Test fun invalid_json_is_reported() {
        val out = ToolArgs.validate(spec(LocalTools.RECALL), "not json")
        assertEquals("Invalid arguments for recall: not valid JSON.", out)
    }

    @Test fun a_number_for_an_integer_is_accepted() {
        assertNull(ToolArgs.validate(spec(LocalTools.SET_TIMER), """{"seconds":300}"""))
    }

    @Test fun a_numeric_string_for_an_integer_is_accepted() {
        assertNull(ToolArgs.validate(spec(LocalTools.SET_TIMER), """{"seconds":"300"}"""))
    }

    @Test fun a_whole_number_written_as_a_decimal_is_accepted_and_read_as_an_integer() {
        assertEquals("300", args(LocalTools.SET_TIMER, """{"seconds":300.0}""")["seconds"])
    }

    @Test fun a_fraction_is_refused_for_an_integer() {
        assertEquals(
            "Invalid arguments for set_timer: seconds must be an integer.",
            ToolArgs.validate(spec(LocalTools.SET_TIMER), """{"seconds":300.5}"""),
        )
    }

    @Test fun an_omitted_optional_argument_is_accepted() {
        assertNull(ToolArgs.validate(spec(LocalTools.SET_TIMER), """{"seconds":300,"label":"tea"}"""))
        assertNull(ToolArgs.validate(spec(LocalTools.SET_TIMER), """{"seconds":300}"""))
    }

    @Test fun an_extra_argument_is_allowed() {
        assertNull(ToolArgs.validate(spec(LocalTools.RECALL), """{"query":"milk","unexpected":1}"""))
    }

    @Test fun a_wrong_but_parseable_boolean_is_reported() {
        val out = ToolArgs.validate(spec(LocalTools.SET_TIMER), """{"seconds":300,"label":true}""")
        assertTrue(out, out.orEmpty().contains("label must be a string"))
    }

    @Test fun decide_options_sent_as_a_json_array_are_read_one_per_line() {
        // The shape an Open WebUI model sends for a list argument.
        val out = args(LocalTools.DECIDE, """{"situation":"hungry","options":["a: eat","b: rest"]}""")
        assertEquals("a: eat\nb: rest", out["options"])
    }

    @Test fun decide_options_sent_as_a_json_object_keep_their_keys() {
        val out = args(LocalTools.DECIDE, """{"situation":"hungry","options":{"a":"eat","b":"rest"}}""")
        assertEquals("a: eat\nb: rest", out["options"])
    }

    @Test fun a_list_inside_the_option_list_is_refused() {
        assertEquals(
            "Invalid arguments for decide: options must be a string.",
            ToolArgs.validate(spec(LocalTools.DECIDE), """{"situation":"s","options":["a",["b"]]}"""),
        )
    }

    @Test fun a_json_null_is_missing_not_the_string_null() {
        assertEquals(
            "Invalid arguments for recall: query is required.",
            ToolArgs.validate(spec(LocalTools.RECALL), """{"query":null}"""),
        )
    }

    @Test fun decide_rejects_both_options_and_question() {
        assertEquals(
            "Invalid arguments for decide: give options or question, not both.",
            ToolArgs.validate(
                spec(LocalTools.DECIDE),
                """{"situation":"It is raining.","options":"a: bring umbrella","question":"Is it raining?"}""",
            ),
        )
    }

    @Test fun decide_rejects_neither_options_nor_question() {
        assertEquals(
            "Invalid arguments for decide: give options or question.",
            ToolArgs.validate(spec(LocalTools.DECIDE), """{"situation":"It is raining."}"""),
        )
    }

    @Test fun decide_accepts_valid_options_example() {
        val example = spec(LocalTools.DECIDE).example!!
        val json = example.removePrefix("${LocalTools.DECIDE} ")
        assertNull(ToolArgs.validate(spec(LocalTools.DECIDE), json))
    }

    @Test fun decide_accepts_valid_question_only() {
        assertNull(
            ToolArgs.validate(
                spec(LocalTools.DECIDE),
                """{"situation":"It is raining.","question":"The user needs an umbrella."}""",
            ),
        )
    }

    @Test fun runner_readonly_tools_accept_valid_examples() {
        for (name in listOf(LocalTools.RUNNER_STATUS, LocalTools.BOARD_SUMMARY, LocalTools.GRAPH_INSPECT)) {
            val s = spec(name)
            val json = s.example!!.removePrefix("$name ")
            assertNull("Expected valid example for $name", ToolArgs.validate(s, json))
        }
    }
}
