package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * A local-only value is tracked even when another record quotes it: the Router uses these values to keep any off-device
 * tool away from the turn, and the on-device blocks keep the quoted line as written.
 */
class LocalOnlyValuesTest {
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

    @Test fun on_device_block_keeps_the_quoted_local_only_value() {
        val records = listOf(
            rec("home_address", "12 Elm Street", tags = listOf("local-only")),
            rec("commute", "bus from 12 Elm Street to the depot"),
        )
        val blocks = MemoryContext.blocks(records, now)
        assertTrue(blocks.local.text.contains("- commute: bus from 12 Elm Street to the depot"))
        assertTrue(blocks.localOnlyValues.contains("12 Elm Street"))
    }

}
