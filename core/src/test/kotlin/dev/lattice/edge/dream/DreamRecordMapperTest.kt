package dev.lattice.edge.dream

import dev.lattice.edge.memory.MemoryProvenance
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryVerificationReceipt
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.memory.MemoryWiki
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** PR 236 re-audit requirement: the mapper sets verified from VERIFIED, so verified records reach a pass. */
class DreamRecordMapperTest {
    private val now = Instant.parse("2026-12-10T00:00:00Z")

    private fun rec(
        key: String,
        value: JsonElement = JsonPrimitive("value of $key"),
        namespace: String = "user",
        status: MemoryVerificationStatus = MemoryVerificationStatus.VERIFIED,
        ttl: Int? = null,
        updatedAt: String = "2026-12-01T00:00:00Z",
    ) = MemoryRecord(
        recordId = "id-$key", namespace = namespace, key = key, value = value, ttlSeconds = ttl,
        provenance = MemoryProvenance(MemorySourceType.EXPLICIT_USER_INPUT, "test", "user", "0".repeat(64)),
        verification = MemoryVerificationReceipt(status, "test", "0".repeat(64), updatedAt),
        createdAt = updatedAt, updatedAt = updatedAt,
    )

    private fun gather(records: List<DreamRecord>, pages: List<DreamWikiPage> = emptyList()) = DreamGather.gather(
        DreamGatherInput(emptyList(), emptyList(), emptyList(), records, pages, cutoffMessageId = 0L, cloud = false),
    )

    @Test fun a_verified_record_maps_verified_and_passes_the_gather() {
        val r = DreamRecordMapper.record(rec("tea"), now)
        assertTrue(r.verified)
        assertEquals("value of tea", r.text)
        assertEquals(listOf(r), gather(listOf(r)).records)
    }

    @Test fun unverified_and_failed_records_map_unverified_and_are_dropped() {
        val u = DreamRecordMapper.record(rec("a", status = MemoryVerificationStatus.UNVERIFIED), now)
        val f = DreamRecordMapper.record(rec("b", status = MemoryVerificationStatus.FAILED), now)
        assertFalse(u.verified)
        assertFalse(f.verified)
        val g = gather(listOf(u, f))
        assertTrue(g.records.isEmpty())
        assertEquals(2, g.excluded[DreamGather.EX_UNVERIFIED])
    }

    @Test fun a_verified_wiki_page_maps_verified_and_passes_the_gather() {
        val page = rec("tea-notes", MemoryWiki.value("Tea notes", "Green tea at noon"), namespace = MemoryWiki.NAMESPACE)
        val (recs, pages) = DreamRecordMapper.split(listOf(page, rec("x")), now)
        assertEquals(1, recs.size)
        assertEquals(1, pages.size)
        assertTrue(pages[0].verified)
        assertEquals("Tea notes", pages[0].title)
        assertEquals(1, gather(emptyList(), pages).wikiPages.size)
    }

    @Test fun ttl_past_updated_at_is_expired() {
        assertTrue(DreamRecordMapper.record(rec("old", ttl = 60), now).expired)
        assertFalse(DreamRecordMapper.record(rec("fresh", ttl = 60 * 60 * 24 * 30), now).expired)
    }
}
