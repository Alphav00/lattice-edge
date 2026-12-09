package dev.lattice.edge.dream

import dev.lattice.edge.screen.LocalOnlyRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The privacy filter of a dream pass, including the cloud-safety fixture. */
class DreamGatherTest {
    private val cutoff = 1_000L
    private val after = 2_000L
    private val secret = "my-vault-passphrase-42"

    private fun msg(
        id: Long, text: String = "hello $id", createdAt: Long = after, session: Long = 1,
        isPrivate: Boolean = false, routeReason: String? = null, isError: Boolean = false,
    ) = DreamMessage(id, session, "USER", text, createdAt, isPrivate, routeReason, isError)

    private fun note(id: Long, text: String = "note $id", isPrivate: Boolean = false, deletedAt: Long? = null) =
        DreamNote(id, text, "user", isPrivate, after, deletedAt = deletedAt)

    private fun input(
        cloud: Boolean,
        messages: List<DreamMessage> = emptyList(),
        reactions: List<DreamReaction> = emptyList(),
        notes: List<DreamNote> = emptyList(),
        records: List<DreamRecord> = emptyList(),
        pages: List<DreamWikiPage> = emptyList(),
        noDream: Set<Long> = emptySet(),
        localOnlyValues: List<String> = emptyList(),
        allowOnDeviceOnlyRows: Boolean = false,
        allowPrivateNotesOnDevice: Boolean = false,
    ) = DreamGatherInput(
        messages, reactions, notes, records, pages, noDream, cutoff, cloud, localOnlyValues,
        allowOnDeviceOnlyRows, allowPrivateNotesOnDevice,
    )

    private fun rec(id: String, tags: List<String> = emptyList(), text: String = "value $id", active: Boolean = true, expired: Boolean = false) =
        DreamRecord(id, "user", "key.$id", text, tags, active, expired)

    private fun page(slug: String, tags: List<String> = emptyList(), title: String = "Title $slug", body: String = "body $slug") =
        DreamWikiPage(slug, title, body, tags)

    /** The fixture: one safe item of each kind and one item per cloud leak. */
    private fun fixture(cloud: Boolean, allowRows: Boolean = false, allowNotes: Boolean = false) = input(
        cloud = cloud,
        messages = listOf(
            msg(1, "safe message"),
            msg(2, "private mode message", isPrivate = true),
            msg(3, "screen text row", routeReason = "private: on-device only; ${LocalOnlyRows.MARKER}"),
            msg(4, "old message before v7", createdAt = cutoff - 1),
            msg(5, "no-dream session message", session = 9),
            msg(6, "error text", isError = true),
            msg(7, "I said $secret out loud"),
        ),
        reactions = listOf(
            DreamReaction(1, 1, "👍", after),
            DreamReaction(2, 2, "👍", after),
            DreamReaction(3, 4, "🔥", after),
        ),
        notes = listOf(
            note(1, "safe note"),
            note(2, "private note text", isPrivate = true),
            note(3, "deleted note", deletedAt = after),
            note(4, "note with $secret inside"),
        ),
        records = listOf(
            rec("a"),
            rec("b", tags = listOf("Local_Only"), text = "local-only record value"),
            rec("c", tags = listOf("no-ai")),
            rec("d", expired = true),
            rec("e", active = false),
        ),
        pages = listOf(
            page("open"),
            page("secret-page", tags = listOf("local-only"), title = "Secret title"),
            page("hidden", tags = listOf("No AI")),
        ),
        noDream = setOf(9L),
        localOnlyValues = listOf(secret, "ab"),
        allowOnDeviceOnlyRows = allowRows,
        allowPrivateNotesOnDevice = allowNotes,
    )

    private fun allText(r: DreamGatherResult): String =
        (r.messages.map { it.text } + r.notes.map { it.text } + r.records.flatMap { listOf(it.key, it.text) } +
            r.wikiPages.flatMap { listOf(it.slug, it.title, it.body) }).joinToString("\n")

    @Test fun cloud_gather_has_none_of_the_leaks() {
        val r = DreamGather.gather(fixture(cloud = true, allowRows = true, allowNotes = true))
        assertEquals(listOf(1L), r.messages.map { it.id })
        assertEquals(listOf(1L), r.reactions.map { it.id })
        assertEquals(listOf(1L), r.notes.map { it.id })
        assertEquals(listOf("a"), r.records.map { it.recordId })
        assertEquals(listOf("open"), r.wikiPages.map { it.slug })
        val text = allText(r)
        for (leak in listOf(
            "local-only record value", "private note text", "screen text row", "private mode message",
            "old message before v7", "no-dream session", "Secret title", secret, "deleted note", "error text",
        )) assertFalse("leaked: $leak", text.contains(leak))
    }

    @Test fun cloud_ignores_the_on_device_allowances() {
        val strict = DreamGather.gather(fixture(cloud = true))
        val lax = DreamGather.gather(fixture(cloud = true, allowRows = true, allowNotes = true))
        assertEquals(strict, lax)
    }

    @Test fun on_device_keeps_local_only_records_and_pages_but_never_private_mode_or_old_rows() {
        val r = DreamGather.gather(fixture(cloud = false))
        assertEquals(listOf(1L, 7L), r.messages.map { it.id })
        assertEquals(listOf("a", "b"), r.records.map { it.recordId })
        assertEquals(listOf("open", "secret-page"), r.wikiPages.map { it.slug })
        // Private notes and on-device-only rows are out unless allowed.
        assertEquals(listOf(1L, 4L), r.notes.map { it.id })
    }

    @Test fun on_device_allowances_bring_back_marked_rows_and_private_notes_only() {
        val r = DreamGather.gather(fixture(cloud = false, allowRows = true, allowNotes = true))
        assertEquals(listOf(1L, 3L, 7L), r.messages.map { it.id })
        assertEquals(listOf(1L, 2L, 4L), r.notes.map { it.id })
        assertFalse(r.messages.any { it.isPrivate || it.createdAt < cutoff || it.sessionId == 9L })
    }

    @Test fun cutoff_is_exclusive_of_older_rows_and_keeps_rows_at_the_cutoff() {
        val r = DreamGather.gather(input(false, messages = listOf(msg(1, createdAt = cutoff - 1), msg(2, createdAt = cutoff))))
        assertEquals(listOf(2L), r.messages.map { it.id })
    }

    @Test fun reactions_follow_their_message() {
        val r = DreamGather.gather(fixture(cloud = false))
        assertEquals(listOf(1L), r.reactions.map { it.id })
        assertEquals(2, r.excluded[DreamGather.EX_REACTION_ON_DROPPED])
    }

    @Test fun legacy_marker_counts_as_on_device_only() {
        val r = DreamGather.gather(input(false, messages = listOf(msg(1, routeReason = LocalOnlyRows.LEGACY_MARKER))))
        assertTrue(r.messages.isEmpty())
    }

    @Test fun short_local_only_values_are_not_used_to_mask() {
        val r = DreamGather.gather(input(true, messages = listOf(msg(1, "an ab cd"))))
        assertEquals(1, r.messages.size)
        val r2 = DreamGather.gather(input(true, messages = listOf(msg(1, "an ab cd")), localOnlyValues = listOf("ab")))
        assertEquals(1, r2.messages.size)
    }

    @Test fun masked_value_match_ignores_case() {
        val r = DreamGather.gather(input(true, notes = listOf(note(1, "the MY-VAULT-PASSPHRASE-42 is here")), localOnlyValues = listOf(secret)))
        assertTrue(r.notes.isEmpty())
    }

    @Test fun excluded_counts_name_the_rules() {
        val r = DreamGather.gather(fixture(cloud = true))
        assertEquals(1, r.excluded[DreamGather.EX_BEFORE_CUTOFF])
        assertEquals(1, r.excluded[DreamGather.EX_NO_DREAM_SESSION])
        assertEquals(1, r.excluded[DreamGather.EX_ERROR_ROW])
        assertEquals(1, r.excluded[DreamGather.EX_ON_DEVICE_ONLY])
        assertEquals(1, r.excluded[DreamGather.EX_DELETED])
        assertEquals(2, r.excluded[DreamGather.EX_NO_AI])
        assertEquals(1, r.excluded[DreamGather.EX_EXPIRED])
        assertEquals(1, r.excluded[DreamGather.EX_INACTIVE])
        assertEquals(2, r.excluded[DreamGather.EX_LOCAL_ONLY_TAG])
        // Private message and private note.
        assertEquals(2, r.excluded[DreamGather.EX_PRIVATE])
        // Message 7, note 4: the masked value.
        assertEquals(2, r.excluded[DreamGather.EX_LOCAL_ONLY_VALUE])
    }

    @Test fun nothing_in_nothing_out() {
        val r = DreamGather.gather(input(true))
        assertTrue(r.messages.isEmpty() && r.notes.isEmpty() && r.records.isEmpty() && r.wikiPages.isEmpty() && r.excluded.isEmpty())
    }
}
