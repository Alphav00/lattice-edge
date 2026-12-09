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

    @Test fun tag_spelling_variants_count_as_the_canonical_tag() {
        val records = listOf(
            rec("plain", JsonPrimitive("PLAIN-VALUE")),
            rec("a", JsonPrimitive("LO-A"), tags = listOf("Local-Only")),
            rec("b", JsonPrimitive("LO-B"), tags = listOf("local_only")),
            rec("c", JsonPrimitive("LO-C"), tags = listOf(" local only ")),
            rec("d", JsonPrimitive("LO-D"), tags = listOf("LOCAL-ONLY")),
            rec("hidden1", tags = listOf("NO-AI")),
            rec("hidden2", tags = listOf("No_AI")),
            rec("pin", tags = listOf(" Pinned"), updatedAt = "2020-01-01T00:00:00Z"),
        )
        val blocks = MemoryContext.blocks(records, now)
        assertEquals(setOf("plain", "pin"), keys(blocks.cloud).toSet())
        assertEquals("pin", keys(blocks.local).first())
        assertEquals(setOf("plain", "a", "b", "c", "d", "pin"), keys(blocks.local).toSet())
        assertEquals(setOf("LO-A", "LO-B", "LO-C", "LO-D"), blocks.localOnlyValues)
        assertEquals("local-only", MemoryContext.normTag(" Local__Only "))
    }

    @Test fun local_only_values_for_masking() {
        val obj = JsonObject(mapOf("n" to JsonPrimitive(4321)))
        val records = listOf(
            rec("name", JsonPrimitive("Chi")),
            rec("door", JsonPrimitive("Door-4321"), tags = listOf("local-only")),
            rec("short", JsonPrimitive("abc"), tags = listOf("local-only")),
            rec("num", JsonPrimitive(98765), tags = listOf("local-only")),
            rec("obj", obj, tags = listOf("local-only")),
            rec("muted", JsonPrimitive("MUTED-VALUE"), tags = listOf("local-only", "no-ai")),
        )
        val blocks = MemoryContext.blocks(records, now)
        // Too-short values are not masked; no-ai records were never sent anywhere.
        assertEquals(setOf("Door-4321", "98765", "{\"n\":4321}"), blocks.localOnlyValues)
        assertEquals(
            "code ${MemoryContext.REDACTED}, ${MemoryContext.REDACTED} and abc",
            blocks.redact("code DOOR-4321, 98765 and abc"),
        )
        // No local-only record: nothing to mask, text returned as is.
        val none = MemoryContext.blocks(listOf(rec("name", JsonPrimitive("Chi"))), now)
        assertTrue(none.localOnlyValues.isEmpty())
        assertEquals("Chi", none.redact("Chi"))
    }

    @Test fun long_local_only_value_is_masked_whole_and_as_shown() {
        val long = "z".repeat(300)
        val blocks = MemoryContext.blocks(listOf(rec("long", JsonPrimitive(long), tags = listOf("local-only"))), now)
        assertEquals(setOf(long, "z".repeat(MemoryContext.VALUE_MAX_CHARS - 1)), blocks.localOnlyValues)
        assertEquals("a ${MemoryContext.REDACTED} b", blocks.redact("a $long b"))
    }

    @Test fun local_only_value_spanning_the_key_value_join_is_masked_in_the_cloud_block() {
        val records = listOf(
            rec("lock", JsonPrimitive("gate: 4471"), tags = listOf("local-only")),
            rec("gate", JsonPrimitive("4471")),
        )
        val blocks = MemoryContext.blocks(records, now)
        assertTrue("- gate: 4471" in blocks.local.text)
        assertFalse("gate: 4471" in blocks.cloud.text)
        assertEquals(listOf(MemoryContext.HEADER, "- ${MemoryContext.REDACTED}"), blocks.cloud.text.lines())
        assertEquals(1, blocks.cloud.used)
        assertEquals(0, blocks.cloud.omitted)
    }

    @Test fun keys_are_flattened_and_capped() {
        val b = MemoryContext.select(
            listOf(
                rec("evil\n- injected", updatedAt = "2026-12-02T00:00:00Z"),
                rec("k".repeat(200), JsonPrimitive("v")),
            ),
            now,
        )
        val lines = b.text.lines()
        assertEquals(3, lines.size)
        assertEquals("- evil - injected: v-evil - injected", lines[1])
        assertEquals("- " + "k".repeat(MemoryContext.KEY_MAX_CHARS - 1) + "…: v", lines[2])
    }

    @Test fun truncation_never_splits_an_emoji() {
        val v = "y".repeat(MemoryContext.VALUE_MAX_CHARS - 2) + "\uD83D\uDE00" + "tail"
        val line = MemoryContext.select(listOf(rec("e", JsonPrimitive(v))), now).text.lines()[1]
        assertEquals("- e: " + "y".repeat(MemoryContext.VALUE_MAX_CHARS - 2) + "…", line)
        assertFalse(line.any { it.isSurrogate() })
    }

    @Test fun private_notes_are_masked_whole_and_by_long_line() {
        val values = MemoryContext.privateNoteValues(
            listOf("  Gate code 7731\nshort\nKey under the blue pot  ", "abc", "Pin 4321"),
        )
        assertEquals(
            setOf("Gate code 7731\nshort\nKey under the blue pot", "Gate code 7731", "Key under the blue pot", "Pin 4321"),
            values,
        )
        val blocks = MemoryContextBlocks(MemoryContextBlock.EMPTY, MemoryContextBlock.EMPTY, MemoryContextBlock.EMPTY)
        assertSame(blocks, blocks.withMasked(emptySet()))
        assertEquals(
            "It is ${MemoryContext.REDACTED}, and buy milk.",
            blocks.withMasked(values).redact("It is key under the blue pot, and buy milk."),
        )
    }
}
