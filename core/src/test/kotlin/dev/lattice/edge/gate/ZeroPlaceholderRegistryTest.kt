package dev.lattice.edge.gate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The compiled-in ZP rules must equal docs/zp-patterns.json, the registry Python reads. */
class ZeroPlaceholderRegistryTest {
    @Test fun compiled_rules_equal_the_registry() {
        val file = listOf(File("docs/zp-patterns.json"), File("../docs/zp-patterns.json")).first { it.isFile }
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        val precedence = root.getValue("precedence").jsonArray.map { it.jsonPrimitive.content }
        val byId = root.getValue("patterns").jsonArray.associateBy { it.jsonObject.getValue("gate_id").jsonPrimitive.content }

        assertEquals(precedence, ZeroPlaceholderGate.RULES.map { it.gateId })
        assertEquals(precedence.toSet(), byId.keys)
        for (rule in ZeroPlaceholderGate.RULES) {
            val e = byId.getValue(rule.gateId).jsonObject
            assertEquals(rule.gateId, e.getValue("code").jsonPrimitive.content, rule.code)
            assertEquals(rule.gateId, e.getValue("pattern").jsonPrimitive.content, rule.pattern)
            assertEquals(rule.gateId, e.getValue("ignore_case").jsonPrimitive.boolean, rule.ignoreCase)
            assertEquals(rule.gateId, e.getValue("word_boundary").jsonPrimitive.boolean, rule.wordBoundary)
        }
    }
}
