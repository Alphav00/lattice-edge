package dev.lattice.edge.data.memory

import dev.lattice.edge.memory.MemoryRecord
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * Read-side shapes for the Memory Store screens (issue #124 item 4). Nothing here writes: they are
 * computed from memory_records and memory_audit_log rows, so no Room schema changes.
 */

/** One memory_audit_log row for a record, newest first in [MemoryStoreRepository.history]. */
data class MemoryHistoryEntry(
    val seq: Long,
    val operation: String,
    val fromVersion: Int,
    val toVersion: Int,
    val stateSha12: String,
    val actorRole: String,
    /** VERIFIED, REJECTED or ROLLED_BACK. */
    val status: String,
    val errorCode: String?,
    val timestamp: String,
)

/** The live checks a draft can run without writing: G1 (shape), G2 (placeholders), G3 (repeat). */
enum class MemoryCheck { G1_SHAPE, G2_PLACEHOLDERS, G3_REPEAT }

enum class MemoryCheckState { PASSED, FAILED, NOT_RUN }

data class MemoryCheckResult(
    val check: MemoryCheck,
    val state: MemoryCheckState,
    /** Why it failed or did not run; null when it passed. */
    val message: String? = null,
)

/** When a record stops being served, from its ttl_seconds and updated_at. */
sealed interface MemoryExpiry {
    data object Never : MemoryExpiry
    data class Expires(val at: Instant) : MemoryExpiry
    data class Expired(val at: Instant) : MemoryExpiry
}

/** Why a record is on the Deleted list. */
enum class MemoryRemovedState { DELETED, EXPIRED }

/** A row on the Deleted list: a tombstone, or an active record whose time to live has run out. */
data class MemoryRemovedEntry(
    val record: MemoryRecord,
    val state: MemoryRemovedState,
    /** When it was deleted (tombstone updated_at) or when it expired. */
    val since: Instant?,
)

/**
 * Expiry of [record] at [now]. The repository treats an expired record as not found but leaves it
 * active; this computes the state instead of a background job changing it (design note n4).
 */
fun memoryExpiryOf(record: MemoryRecord, now: Instant): MemoryExpiry {
    val ttl = record.ttlSeconds ?: return MemoryExpiry.Never
    val updated = parseMemoryInstantOrNull(record.updatedAt) ?: return MemoryExpiry.Never
    val at = updated.plusSeconds(ttl.toLong())
    return if (at.isBefore(now)) MemoryExpiry.Expired(at) else MemoryExpiry.Expires(at)
}

/** Tombstones and expired records from [records], most recently removed first. */
fun memoryRemovedEntries(records: List<MemoryRecord>, now: Instant): List<MemoryRemovedEntry> =
    records.mapNotNull { rec ->
        if (!rec.active) {
            MemoryRemovedEntry(rec, MemoryRemovedState.DELETED, parseMemoryInstantOrNull(rec.updatedAt))
        } else {
            when (val exp = memoryExpiryOf(rec, now)) {
                is MemoryExpiry.Expired -> MemoryRemovedEntry(rec, MemoryRemovedState.EXPIRED, exp.at)
                else -> null
            }
        }
    }.sortedWith(compareByDescending<MemoryRemovedEntry> { it.since ?: Instant.EPOCH }.thenBy { it.record.recordId })

internal fun parseMemoryInstantOrNull(value: String): Instant? = try {
    OffsetDateTime.parse(value).toInstant()
} catch (_: DateTimeParseException) {
    null
}
