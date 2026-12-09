package dev.lattice.edge.data.memory

import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryErrorCode
import dev.lattice.edge.memory.MemoryFailure
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryUpdateRequest
import dev.lattice.edge.memory.MemoryWiki
import dev.lattice.edge.memory.WikiPage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Locale

/**
 * Memory > Wiki over the Memory Store: one record per page in [MemoryWiki.NAMESPACE], key = slug.
 * Every write goes through [MemoryStoreRepository], so pages pass gates G1 to G5 (a body with a
 * placeholder is refused with the gate's message), keep their history and move to Memory > Deleted.
 * Only Chi writes pages: [SOURCE_REF] marks the editor, source_type explicit_user_input.
 */
class WikiPages(private val memory: MemoryStoreRepository) {
    /** Active pages, by title. */
    fun observe(): Flow<List<WikiPage>> = memory.observeActive().map { records -> sorted(records.mapNotNull(MemoryWiki::pageOf)) }

    suspend fun list(): List<WikiPage> = sorted(memory.list(MemoryWiki.NAMESPACE).mapNotNull(MemoryWiki::pageOf))

    /**
     * Creates the page [slug] ([existing] null) or updates [existing] (its slug stays). Tags other
     * than `in-chat` and `local-only` are kept; those two follow [inChat] and [localOnly].
     */
    suspend fun save(
        existing: WikiPage?,
        slug: String,
        title: String,
        body: String,
        inChat: Boolean,
        localOnly: Boolean,
    ): MemoryResult<MemoryRecord> {
        if (title.isBlank()) return refuse("Give the page a title.")
        if (body.isBlank()) return refuse("The page is empty. Write something first.")
        val value = MemoryWiki.value(title, body)
        val kept = existing?.record?.tags.orEmpty().filter {
            val t = MemoryContext.normTag(it)
            t != MemoryWiki.TAG_IN_CHAT && t != MemoryContext.TAG_LOCAL_ONLY
        }
        val tags = kept + listOfNotNull(
            MemoryWiki.TAG_IN_CHAT.takeIf { inChat },
            MemoryContext.TAG_LOCAL_ONLY.takeIf { localOnly },
        )
        if (existing == null) {
            if (!MemoryWiki.isValidSlug(slug)) {
                return refuse("The page name must be lower-case letters, digits and single dashes, at most ${MemoryWiki.SLUG_MAX_CHARS} characters.")
            }
            return memory.create(
                MemoryCreateRequest(
                    namespace = MemoryWiki.NAMESPACE,
                    key = slug,
                    value = value,
                    tags = tags,
                    sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                    sourceRef = SOURCE_REF,
                    actorRole = ACTOR,
                ),
            )
        }
        return memory.update(
            MemoryUpdateRequest(
                recordId = existing.record.recordId,
                expectedVersion = existing.record.version,
                value = value,
                tags = tags,
                ttlSeconds = existing.record.ttlSeconds,
                sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                sourceRef = SOURCE_REF,
                actorRole = ACTOR,
            ),
        )
    }

    /** Moves the page to Memory > Deleted, where it can be restored. */
    suspend fun delete(page: WikiPage): MemoryResult<MemoryRecord> =
        memory.softDelete(page.record.recordId, page.record.version, ACTOR)

    private fun sorted(pages: List<WikiPage>): List<WikiPage> =
        pages.sortedWith(compareBy<WikiPage> { it.title.lowercase(Locale.ROOT) }.thenBy { it.slug })

    private fun refuse(message: String): MemoryResult<MemoryRecord> =
        MemoryResult.Failure(MemoryFailure(MemoryErrorCode.ERR_SCHEMA_INVALID, "WIKI", message))

    companion object {
        const val SOURCE_REF = "wiki_editor"
        const val ACTOR = "user"
    }
}
