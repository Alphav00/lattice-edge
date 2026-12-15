package dev.lattice.edge.tools

import dev.lattice.edge.model.ToolSpec
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every local tool hint: one line of at most 160 chars and exactly one example of at most 200. */
class LocalToolsHintsTest {
    private fun jsonPart(spec: ToolSpec): String {
        val example = spec.example ?: error("${spec.name} has no example")
        assertTrue("${spec.name} example must start with its name", example.startsWith("${spec.name} "))
        return example.removePrefix("${spec.name} ").trim()
    }

    @Test fun every_local_tool_has_a_short_description_and_one_example() {
        assertTrue(LocalTools.specs.isNotEmpty())
        for (spec in LocalTools.specs) {
            assertTrue("${spec.name} description is blank", spec.description.isNotBlank())
            assertTrue("${spec.name} description too long: ${spec.description.length}", spec.description.length <= TOOL_HINT_MAX_CHARS)

            val hint = spec.hintLine()
            assertTrue("${spec.name} hint too long: ${hint.length}", hint.length <= TOOL_HINT_MAX_CHARS)
            if (spec.sideEffect) assertTrue("${spec.name} write hint must say it asks first", hint.endsWith(TOOL_ASKS_SUFFIX))
            if (!spec.sideEffect) assertTrue("${spec.name} is not a write tool", !hint.endsWith(TOOL_ASKS_SUFFIX))

            val example = spec.example
            assertNotNull("${spec.name} has no example", example)
            assertTrue("${spec.name} example too long: ${example!!.length}", example.length <= TOOL_EXAMPLE_MAX_CHARS)

            val text = spec.hintText()
            assertEquals("${spec.name} must show exactly one example", 1, Regex("Example:").findAll(text).count())
            assertEquals("${spec.name} must show exactly one example line", 1, text.lines().count { it.startsWith("Example: ") })
            assertEquals(spec.name + ": " + hint + "\nExample: " + example, text)
        }
    }

    @Test fun every_local_tool_example_json_parses_with_the_tool_args() {
        for (spec in LocalTools.specs) {
            val parsed = ToolArgs.parse(spec, jsonPart(spec))
            assertTrue("${spec.name} example JSON does not parse: $parsed", parsed is ToolArgs.Parsed.Ok)
        }
    }

    @Test fun openai_tool_description_carries_the_same_hint_and_one_example() {
        for (spec in LocalTools.specs) {
            val function = spec.toOpenAiTool().getValue("function").jsonObject
            assertEquals(spec.name, function.getValue("name").jsonPrimitive.content)
            val description = function.getValue("description").jsonPrimitive.content
            assertEquals(spec.hintText(), description)
            assertEquals("${spec.name} must send exactly one example", 1, Regex("Example:").findAll(description).count())
            val firstLine = description.lineSequence().first()
            assertTrue("${spec.name} first line too long", firstLine.length <= TOOL_HINT_MAX_CHARS)
            assertTrue("${spec.name} hint must be a single line", description.lines().first().length == spec.name.length + 2 + spec.hintLine().length)
        }
    }
}
