package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The Open WebUI block must not carry a local-only value, even when another record quotes it: the
 * Router masks local-only values in every message it sends there, and attaches the cloud block as is.
 */
class CloudBlockLocalOnlyMaskingTest {
    private val now = Instant.parse("2026-12-09T12:00:00Z")

    private fun rec(key: String, value: String, tags: List<String> = emptyList()) = rec(key, JsonPrimitive(value), "user", tags)

    private fun rec(key: String, value: JsonElement, namespace: String, tags: List<String> = emptyList()) = MemoryRecord(
        recordId = "id-$namespace-$key",
        namespace = namespace,
        key = key,
        value = value,
        tags = tags,
        provenance = MemoryProvenance(MemorySourceType.EXPLICIT_USER_INPUT, "test", "user", "0".repeat(64)),
        verification = MemoryVerificationReceipt(MemoryVerificationStatus.VERIFIED, "test", "0".repeat(64), "2026-12-01T10:00:00Z"),
        createdAt = "2026-12-01T10:00:00Z",
        updatedAt = "2026-12-01T10:00:00Z",
    )

    @Test fun cloud_block_masks_a_local_only_value_quoted_by_another_record() {
        val records = listOf(
            rec("home_address", "12 Elm Street", tags = listOf("local-only")),
            rec("commute", "bus from 12 Elm Street to the depot"),
        )
        val blocks = MemoryContext.blocks(records, now)
        assertTrue(blocks.localOnlyValues.contains("12 Elm Street"))
        val cloud = blocks.cloud.text
        assertFalse(
            "cloud block leaks a local-only value:\n$cloud",
            blocks.localOnlyValues.any { cloud.contains(it, ignoreCase = true) },
        )
    }

    @Test fun on_device_block_keeps_the_quoted_local_only_value() {
        val records = listOf(
            rec("home_address", "12 Elm Street", tags = listOf("local-only")),
            rec("commute", "bus from 12 Elm Street to the depot"),
        )
        val blocks = MemoryContext.blocks(records, now)
        assertTrue(blocks.local.text.contains("- commute: bus from 12 Elm Street to the depot"))
        assertTrue(blocks.cloud.text.contains("- commute: bus from ${MemoryContext.REDACTED} to the depot"))
    }

    @Test fun cloud_block_keeps_a_record_with_no_local_only_content_unchanged() {
        val records = listOf(
            rec("home_address", "12 Elm Street", tags = listOf("local-only")),
            rec("favourite_tea", "jasmine green tea"),
        )
        val blocks = MemoryContext.blocks(records, now)
        assertEquals("${MemoryContext.HEADER}\n- favourite_tea: jasmine green tea", blocks.cloud.text)
    }

    @Test fun cloud_block_stays_within_its_cap_when_many_records_quote_a_short_local_only_value() {
        val records = listOf(rec("home", "12 Elm", tags = listOf("local-only"))) +
            (1..40).map { i -> rec("note_%02d".format(i), "12 Elm ".repeat(28).trim()) }
        val blocks = MemoryContext.blocks(records, now)
        val cloud = blocks.cloud
        assertTrue("cloud block is ${cloud.text.length} chars", cloud.text.length <= MemoryContext.CLOUD_MAX_CHARS)
        assertFalse(cloud.text.contains("12 Elm"))
        assertEquals(40, cloud.used + cloud.omitted)
        assertEquals(cloud.used, cloud.text.split("\n- ").size - 1)
        assertTrue(cloud.omitted > 0)
    }

    @Test fun cloud_block_does_not_leak_part_of_a_local_only_value_cut_at_the_value_cap() {
        val records = listOf(
            rec("home_address", "12 Elm Street", tags = listOf("local-only")),
            rec("long_note", "x".repeat(192) + " 12 Elm Street"),
        )
        val blocks = MemoryContext.blocks(records, now)
        val cloud = blocks.cloud.text
        assertFalse("cloud block leaks part of a local-only value:\n$cloud", cloud.contains("Elm"))
        assertTrue(cloud.contains("- long_note: " + "x".repeat(192) + " [local"))
    }

    @Test fun cloud_block_keeps_the_header_and_lexicon_prefix_when_a_local_only_value_is_a_word_in_them() {
        val thumbsUp = "\uD83D\uDC4D"
        val records = listOf(
            rec("secret_word", "remember", tags = listOf("local-only")),
            rec("other_word", "reactions", tags = listOf("local-only")),
            rec("favourite_tea", "jasmine green tea"),
            rec(thumbsUp, EmojiLexicon.value("good answer", ReactionEffect.SIGNAL, asked = 1), namespace = EmojiLexicon.NAMESPACE),
        )
        val blocks = MemoryContext.blocks(records, now, reactions = ReactionTurn(lexicon = true))
        assertEquals(
            "${MemoryContext.HEADER}\n- favourite_tea: jasmine green tea\n\n${MemoryContext.LEXICON_PREFIX}$thumbsUp = good answer",
            blocks.cloud.text,
        )
    }
}
