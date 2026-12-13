package dev.lattice.edge.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The schema check the runner applies to both on-device and Open WebUI calls. */
class ToolArgsTest {
    private fun spec(name: String) = LocalTools.spec(name)!!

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
}
