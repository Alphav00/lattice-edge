package dev.lattice.edge.memory

import dev.lattice.edge.model.EngineId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MemoryContextTest {
    private val now = Instant.parse("2026-12-09T12:00:00Z")

    private fun rec(
        key: String,
        value: JsonElement = JsonPrimitive("v-$key"),
        namespace: String = "user",
        tags: List<String> = emptyList(),
        updatedAt: String = "2026-12-01T10:00:00Z",
        ttlSeconds: Int? = null,
        active: Boolean = true,
        status: MemoryVerificationStatus = MemoryVerificationStatus.VERIFIED,
    ) = MemoryRecord(
        recordId = "id-$namespace-$key",
        namespace = namespace,
        key = key,
        value = value,
        active = active,
        tags = tags,
        ttlSeconds = ttlSeconds,
        provenance = MemoryProvenance(MemorySourceType.EXPLICIT_USER_INPUT, "test", "user", "0".repeat(64)),
        verification = MemoryVerificationReceipt(status, "test", "0".repeat(64), updatedAt),
        createdAt = updatedAt,
        updatedAt = updatedAt,
    )

    private fun keys(block: MemoryContextBlock): List<String> =
        block.text.lines().drop(1).map { it.removePrefix("- ").substringBefore(":") }

    @Test fun leaves_out_expired_tombstoned_unverified_no_ai_and_off_list_records() {
        val records = listOf(
            rec("keep"),
            rec("expired", ttlSeconds = 60),
            rec("fresh_ttl", ttlSeconds = 30 * 24 * 3600),
            rec("tombstone", active = false),
            rec("unverified", status = MemoryVerificationStatus.UNVERIFIED),
            rec("failed", status = MemoryVerificationStatus.FAILED),
            rec("hidden", tags = listOf("no-ai")),
            rec("other_ns", namespace = "work"),
            rec("lookalike_ns", namespace = "users"),
            rec("child_ns", namespace = "user.prefs"),
        )
        val b = MemoryContext.select(records, now)
        assertEquals(setOf("keep", "fresh_ttl", "child_ns"), keys(b).toSet())
        assertEquals(3, b.used)
        assertEquals(0, b.omitted)
        assertTrue(b.text.startsWith(MemoryContext.HEADER + "\n- "))
    }

    @Test fun pinned_first_then_newest_then_namespace_and_key() {
        val records = listOf(
            rec("b", updatedAt = "2026-12-05T00:00:00Z"),
            rec("a", updatedAt = "2026-12-05T00:00:00Z"),
            rec("a", namespace = "user.x", updatedAt = "2026-12-05T00:00:00Z"),
            rec("newest", updatedAt = "2026-12-08T00:00:00Z"),
            rec("old_pin", tags = listOf("pinned"), updatedAt = "2026-01-01T00:00:00Z"),
        )
        val expected = listOf("old_pin", "newest", "a", "b", "a")
        assertEquals(expected, keys(MemoryContext.select(records, now)))
        // Stable whatever the input order.
        assertEquals(expected, keys(MemoryContext.select(records.reversed(), now)))
        assertEquals(MemoryContext.select(records, now), MemoryContext.select(records.shuffled(java.util.Random(7)), now))
        assertTrue(MemoryContext.select(records, now).text.contains("\n- a: v-a\n- b: v-b\n- a: v-a"))
    }

    @Test fun char_cap_stops_with_correct_counts() {
        val records = (1..50).map { rec("k%02d".format(it), JsonPrimitive("x".repeat(50)), updatedAt = "2026-12-01T10:%02d:00Z".format(it)) }
        val b = MemoryContext.select(records, now, MemoryContextPolicy(maxChars = 400))
        assertTrue(b.text.length <= 400)
        assertEquals(b.used, b.text.lines().size - 1)
        assertEquals(50, b.used + b.omitted)
        assertTrue(b.omitted > 0)
        // A cap too small for any line: empty text, everything counted as left out.
        val none = MemoryContext.select(records, now, MemoryContextPolicy(maxChars = MemoryContext.HEADER.length + 5))
        assertEquals("", none.text)
        assertEquals(0, none.used)
        assertEquals(50, none.omitted)
        assertTrue(none.isEmpty)
    }

    @Test fun long_values_are_cut_with_an_ellipsis() {
        val b = MemoryContext.select(listOf(rec("long", JsonPrimitive("y".repeat(500)))), now)
        val line = b.text.lines()[1]
        assertEquals("- long: " + "y".repeat(MemoryContext.VALUE_MAX_CHARS - 1) + "…", line)
    }

    @Test fun non_string_values_are_rendered_as_canonical_json() {
        val obj = JsonObject(mapOf("z" to JsonPrimitive(1), "a" to JsonArray(listOf(JsonPrimitive(true), JsonPrimitive("s")))))
        val b = MemoryContext.select(listOf(rec("obj", obj), rec("num", JsonPrimitive(42)), rec("str", JsonPrimitive("Chi"))), now)
        assertTrue(b.text, "- obj: {\"a\":[true,\"s\"],\"z\":1}" in b.text)
        assertTrue(b.text, "- num: 42" in b.text)
        assertTrue(b.text, "- str: Chi" in b.text)
    }

    @Test fun multi_line_values_stay_on_one_line() {
        val b = MemoryContext.select(listOf(rec("addr", JsonPrimitive("line1\nline2"))), now)
        assertEquals(listOf(MemoryContext.HEADER, "- addr: line1 line2"), b.text.lines())
    }

    @Test fun local_only_records_are_in_local_blocks_only() {
        val records = listOf(rec("name", JsonPrimitive("Chi")), rec("pin_code", JsonPrimitive("SECRET-1234"), tags = listOf("local-only")))
        val blocks = MemoryContext.blocks(records, now)
        assertTrue("SECRET-1234" in blocks.local.text)
        assertTrue("SECRET-1234" in blocks.nano.text)
        assertFalse("SECRET-1234" in blocks.cloud.text)
        assertTrue("Chi" in blocks.cloud.text)
        assertEquals(2, blocks.local.used)
        assertEquals(1, blocks.cloud.used)
        assertSame(blocks.cloud, blocks.forEngine(EngineId.OWUI))
        assertSame(blocks.local, blocks.forEngine(EngineId.GEMMA))
        assertSame(blocks.local, blocks.forEngine(EngineId.GGUF))
        assertSame(blocks.nano, blocks.forEngine(EngineId.NANO))
    }

    @Test fun each_destination_has_its_own_cap() {
        val records = (1..60).map { rec("k%02d".format(it), JsonPrimitive("x".repeat(60))) }
        val blocks = MemoryContext.blocks(records, now)
        assertTrue(blocks.nano.text.length <= MemoryContext.NANO_MAX_CHARS)
        assertTrue(blocks.local.text.length <= MemoryContext.LOCAL_MAX_CHARS)
        assertTrue(blocks.cloud.text.length <= MemoryContext.CLOUD_MAX_CHARS)
        assertTrue(blocks.nano.used < blocks.local.used && blocks.local.used < blocks.cloud.used)
    }
}
