package dev.lattice.edge.memory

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

    private fun rec(key: String, value: String, tags: List<String> = emptyList()) = MemoryRecord(
        recordId = "id-user-$key",
        namespace = "user",
        key = key,
        value = JsonPrimitive(value),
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
}
