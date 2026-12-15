package dev.lattice.edge.mcp

import dev.lattice.edge.tools.hintLine
import dev.lattice.edge.tools.hintText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpNamingTest {
    private fun schema(required: List<String>, types: Map<String, String> = emptyMap()): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            for (name in required) {
                putJsonObject(name) { put("type", types[name] ?: "string") }
            }
        }
        put("required", JsonPrimitive(required.joinToString(",", "[", "]")).let { kotlinx.serialization.json.JsonArray(required.map { JsonPrimitive(it) }) })
    }

    @Test fun example_is_built_from_required_params_with_type_placeholders() {
        val s = schema(listOf("query", "limit"), mapOf("query" to "string", "limit" to "integer"))
        assertEquals("""{"query":"<string>","limit":"<integer>"}""", McpNaming.exampleFromSchema(s))
        assertEquals("{}", McpNaming.exampleFromSchema(schema(emptyList())))
        assertEquals("{}", McpNaming.exampleFromSchema(null))
    }

    @Test fun example_stays_within_the_limit_and_stays_valid_json() {
        val many = (1..50).map { "parameter_number_$it" }
        val text = McpNaming.exampleFromSchema(schema(many), 200)
        assertTrue("example too long: ${text.length}", text.length <= 200)
        val parsed = Json.parseToJsonElement(text) as? JsonObject
        assertTrue("example is not a JSON object: $text", parsed != null)
        assertTrue(parsed!!.keys.isNotEmpty())
        assertFalse(many.last() in parsed.keys)
    }

    @Test fun slug_is_short_safe_and_unique() {
        val first = McpNaming.slug("Lattice portal", emptySet())
        assertEquals("lattice_portal", first)
        assertEquals("server", McpNaming.slug("!!!", emptySet()))
        assertEquals(16, McpNaming.slug("a very very long server name", emptySet()).length)
        val taken = mutableSetOf<String>()
        val one = McpNaming.slug("Home", taken); taken += one
        val two = McpNaming.slug("Home", taken); taken += two
        val three = McpNaming.slug("home", taken)
        assertEquals("home", one)
        assertEquals("home_2", two)
        assertEquals("home_3", three)
        for (slug in listOf(one, two, three, McpNaming.slug("very long name here", emptySet()))) {
            assertTrue("bad slug $slug", Regex("[a-z0-9_]{1,16}").matches(slug))
        }
    }

    @Test fun qualified_name_is_capped_and_unique() {
        val used = mutableSetOf<String>()
        val a = McpNaming.qualifiedName("home", "search", used)
        val b = McpNaming.qualifiedName("home", "search", used)
        assertEquals("home__search", a)
        assertEquals("home__search_2", b)

        val longName = "x".repeat(90)
        val c = McpNaming.qualifiedName("lattice_portal", longName, used)
        val d = McpNaming.qualifiedName("lattice_portal", longName, used)
        assertTrue(c.length <= McpNaming.MAX_TOOL_NAME)
        assertTrue(d.length <= McpNaming.MAX_TOOL_NAME)
        assertTrue(c.startsWith("lattice_portal__"))
        assertTrue(d.startsWith("lattice_portal__"))
        assertTrue(c != d)
        assertEquals("home__clean_name", McpNaming.qualifiedName("home", " clean name! ", mutableSetOf()))
    }

    @Test fun tools_get_hints_and_one_example_within_the_limits() {
        val used = mutableSetOf<String>()
        val longDesc = "A".repeat(300)
        val tools = listOf(
            McpTool("search", longDesc, """{"query":"<string>"}""", isRead = true, inputSchema = schema(listOf("query"))),
            McpTool("upload", "Send a file.", "{}", isRead = false),
        )
        val qualified = McpNaming.qualifiedTools("lattice_portal", tools, used)
        assertEquals(2, qualified.size)

        val read = qualified[0]
        assertEquals("lattice_portal__search", read.spec.name)
        assertFalse(read.spec.sideEffect)
        assertEquals(160, read.spec.description.length)
        assertTrue(read.spec.hintLine().length <= 160)
        assertFalse(read.spec.hintLine().endsWith("(asks the user first)"))
        assertEquals("""lattice_portal__search {"query":"<string>"}""", read.spec.example)
        assertEquals("""{"query":"<string>"}""", read.exampleJson)
        assertTrue(read.spec.hintText().lines().size == 2)
        assertEquals(1, Regex("Example:").findAll(read.spec.hintText()).count())

        val write = qualified[1]
        assertEquals("lattice_portal__upload", write.spec.name)
        assertTrue(write.spec.sideEffect)
        assertTrue(write.spec.description.length <= 160)
        assertTrue(write.spec.hintLine().endsWith("(asks the user first)"))
        assertTrue(write.spec.hintLine().length <= 160)
        assertEquals("lattice_portal__upload {}", write.spec.example)
        assertTrue(write.spec.example!!.length <= 200)

        val longQualified = McpNaming.qualifiedName("lattice_portal", "y".repeat(90), mutableSetOf())
        val longTool = McpNaming.qualifiedTools("lattice_portal", listOf(McpTool("y".repeat(90), "Run it", "{}", true, inputSchema = schema(listOf("q")))), used)
        assertTrue(longQualified.length <= 64)
        val example = longTool.single().spec.example!!
        assertEquals(longTool.single().spec.name + " {\"q\":\"<string>\"}", example)
        assertTrue(example.length <= 200)
    }

    @Test fun blank_description_and_long_example_stay_in_limits() {
        val used = mutableSetOf<String>()
        val tool = McpTool("ping", "", "{}", true, inputSchema = schema(listOf("alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta", "theta", "iota", "kappa", "lambda", "mu", "nu", "xi", "omicron", "pi")))
        val qualified = McpNaming.qualifiedTools("s", listOf(tool), used).single()
        assertEquals("Run ping on the MCP server.", qualified.spec.description)
        assertTrue(qualified.spec.example!!.length <= 200)
        assertTrue(qualified.spec.hintText().lines().first().length <= 160)
        assertTrue(Json.parseToJsonElement(qualified.exampleJson) is JsonObject)
    }

    @Test fun server_config_and_auth_round_trip_as_json() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val configs = listOf(
            McpServerConfig("a", "Plain", "https://mcp.example.com/mcp"),
            McpServerConfig("b", "Token", "https://mcp.example.com/mcp", McpAuth.Bearer("secret_b"), readOn = true, writeOn = true),
            McpServerConfig("c", "Cloudflare", "https://mcp.example.com/mcp", McpAuth.CfAccess("id_c", "secret_c"), readOn = false, writeOn = false),
        )
        for (config in configs) {
            val text = json.encodeToString(McpServerConfig.serializer(), config)
            assertEquals(config, json.decodeFromString(McpServerConfig.serializer(), text))
        }
        val cf = json.encodeToString(McpServerConfig.serializer(), configs[2])
        assertTrue(cf.contains("cf_access"))
        assertFalse(cf.contains("Plain"))
    }
}
