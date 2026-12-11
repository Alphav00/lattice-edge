package dev.lattice.edge.dream

import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.memory.MemoryWiki
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * Memory Store records to the dream gather's plain types. [DreamRecord.verified] and
 * [DreamWikiPage.verified] are set here from the receipt's VERIFIED status, as MemoryContext does:
 * the gather drops anything with verified = false, so a mapper that forgot it would drop every record.
 */
object DreamRecordMapper {
    fun isVerified(r: MemoryRecord): Boolean = r.verification.status == MemoryVerificationStatus.VERIFIED

    fun isExpired(r: MemoryRecord, now: Instant): Boolean {
        val ttl = r.ttlSeconds ?: return false
        val updated = try { Instant.parse(r.updatedAt) } catch (e: Exception) { return false }
        return updated.plusSeconds(ttl.toLong()).isBefore(now)
    }

    /** The value as text: a JSON string as its content, anything else as JSON. */
    fun valueText(r: MemoryRecord): String {
        val v = r.value
        return if (v is JsonPrimitive && v.isString) v.content else v.toString()
    }

    fun record(r: MemoryRecord, now: Instant): DreamRecord = DreamRecord(
        recordId = r.recordId,
        namespace = r.namespace,
        key = r.key,
        text = valueText(r),
        tags = r.tags,
        active = r.active,
        expired = isExpired(r, now),
        verified = isVerified(r),
    )

    /** Null when [r] is not a wiki page. */
    fun page(r: MemoryRecord, now: Instant): DreamWikiPage? {
        val p = MemoryWiki.pageOf(r) ?: return null
        return DreamWikiPage(
            slug = p.slug,
            title = p.title,
            body = p.body,
            tags = r.tags,
            active = r.active,
            expired = isExpired(r, now),
            verified = isVerified(r),
        )
    }

    /** Wiki pages become [DreamWikiPage]s, every other record a [DreamRecord]. */
    fun split(records: List<MemoryRecord>, now: Instant): Pair<List<DreamRecord>, List<DreamWikiPage>> {
        val recs = ArrayList<DreamRecord>()
        val pages = ArrayList<DreamWikiPage>()
        for (r in records) {
            // A wiki record that holds no page stays a record, so its local-only text is still masked.
            val p = if (r.namespace == MemoryWiki.NAMESPACE) page(r, now) else null
            if (p != null) pages.add(p) else recs.add(record(r, now))
        }
        return recs to pages
    }
}
