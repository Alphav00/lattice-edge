package dev.lattice.edge.dream

import dev.lattice.edge.screen.LocalOnlyRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The privacy filter of a dream pass, including the cloud-safety fixture. */
class DreamGatherTest {
    /** The cutoff watermark: message ids at or below it are pre-v7 history. Fixture messages are 101 to 107. */
    private val cutoff = 100L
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
        sources: Map<Long, SourceFlags> = emptyMap(),
    ) = DreamGatherInput(
        messages, reactions, notes, records, pages, noDream, cutoff, cloud, localOnlyValues,
        allowOnDeviceOnlyRows, allowPrivateNotesOnDevice, sources,
    )

    private fun rec(id: String, tags: List<String> = emptyList(), text: String = "value $id", active: Boolean = true, expired: Boolean = false, verified: Boolean = true) =
        DreamRecord(id, "user", "key.$id", text, tags, active, expired, verified)

    private fun page(slug: String, tags: List<String> = emptyList(), title: String = "Title $slug", body: String = "body $slug", verified: Boolean = true) =
        DreamWikiPage(slug, title, body, tags, verified = verified)

    /** The fixture: one safe item of each kind and one item per cloud leak. */
    private fun fixture(cloud: Boolean, allowRows: Boolean = false, allowNotes: Boolean = false) = input(
        cloud = cloud,
        messages = listOf(
            msg(101, "safe message"),
            msg(102, "private mode message", isPrivate = true),
            msg(103, "screen text row", routeReason = "private: on-device only; ${LocalOnlyRows.MARKER}"),
            msg(cutoff, "old message before v7"),
            msg(105, "no-dream session message", session = 9),
            msg(106, "error text", isError = true),
            msg(107, "I said $secret out loud"),
        ),
        reactions = listOf(
            DreamReaction(1, 101, "👍", after),
            DreamReaction(2, 102, "👍", after),
            DreamReaction(3, cutoff, "🔥", after),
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
        assertEquals(listOf(101L), r.messages.map { it.id })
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
        assertEquals(listOf(101L, 107L), r.messages.map { it.id })
        assertEquals(listOf("a", "b"), r.records.map { it.recordId })
        assertEquals(listOf("open", "secret-page"), r.wikiPages.map { it.slug })
        // Private notes and on-device-only rows are out unless allowed.
        assertEquals(listOf(1L, 4L), r.notes.map { it.id })
    }

    @Test fun on_device_allowances_bring_back_marked_rows_and_private_notes_only() {
        val r = DreamGather.gather(fixture(cloud = false, allowRows = true, allowNotes = true))
        assertEquals(listOf(101L, 103L, 107L), r.messages.map { it.id })
        assertEquals(listOf(1L, 2L, 4L), r.notes.map { it.id })
        assertFalse(r.messages.any { it.isPrivate || it.id <= cutoff || it.sessionId == 9L })
    }

    @Test fun cutoff_drops_ids_at_or_below_the_watermark_whatever_the_clock_says() {
        val r = DreamGather.gather(
            input(false, messages = listOf(msg(cutoff - 1), msg(cutoff, createdAt = Long.MAX_VALUE), msg(cutoff + 1, createdAt = 0))),
        )
        assertEquals(listOf(cutoff + 1), r.messages.map { it.id })
    }

    @Test fun reactions_follow_their_message() {
        val r = DreamGather.gather(fixture(cloud = false))
        assertEquals(listOf(1L), r.reactions.map { it.id })
        assertEquals(2, r.excluded[DreamGather.EX_REACTION_ON_DROPPED])
    }

    @Test fun legacy_marker_counts_as_on_device_only() {
        val r = DreamGather.gather(input(false, messages = listOf(msg(101, routeReason = LocalOnlyRows.LEGACY_MARKER))))
        assertTrue(r.messages.isEmpty())
    }

    @Test fun short_local_only_values_mask_whole_words_on_cloud() {
        val vals = listOf("214")
        assertTrue(DreamGather.gather(input(true, messages = listOf(msg(101, "my locker is 214.")), localOnlyValues = vals)).messages.isEmpty())
        // Part of a longer number or word is not a hit.
        assertEquals(1, DreamGather.gather(input(true, messages = listOf(msg(101, "call 52149 or x214y")), localOnlyValues = vals)).messages.size)
        assertEquals(1, DreamGather.gather(input(true, messages = listOf(msg(101, "an ab cd")))).messages.size)
        // On-device passes do not mask at all.
        assertEquals(1, DreamGather.gather(input(false, messages = listOf(msg(101, "my locker is 214")), localOnlyValues = vals)).messages.size)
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
        // Message 107, note 4: the masked value.
        assertEquals(2, r.excluded[DreamGather.EX_LOCAL_ONLY_VALUE])
    }

    @Test fun nothing_in_nothing_out() {
        val r = DreamGather.gather(input(true))
        assertTrue(r.messages.isEmpty() && r.notes.isEmpty() && r.records.isEmpty() && r.wikiPages.isEmpty() && r.excluded.isEmpty())
    }

    // B1: the cloud gather builds its own masking set; nothing here passes the secret in by hand.

    @Test fun cloud_drops_a_message_quoting_a_local_only_record_without_any_caller_values() {
        val r = DreamGather.gather(
            input(
                true,
                messages = listOf(msg(101, "you told me: Local-Only Record Value, right?"), msg(102, "unrelated")),
                records = listOf(rec("b", tags = listOf("local-only"), text = "local-only record value", active = false)),
            ),
        )
        assertEquals(listOf(102L), r.messages.map { it.id })
        assertEquals(1, r.excluded[DreamGather.EX_LOCAL_ONLY_VALUE])
    }

    @Test fun local_only_record_outside_the_default_namespaces_is_masked() {
        val odd = DreamRecord("z", "some.other.namespace", "key.z", "house alarm 99173", listOf("local-only"), expired = true)
        val r = DreamGather.gather(input(true, notes = listOf(note(1, "alarm is house alarm 99173")), records = listOf(odd)))
        assertTrue(r.notes.isEmpty())
    }

    @Test fun cloud_drops_a_public_note_quoting_a_private_note() {
        val r = DreamGather.gather(
            input(
                true,
                notes = listOf(
                    note(1, "my private diary line about the lawyer", isPrivate = true, deletedAt = after),
                    note(2, "copy: My private diary line about the lawyer"),
                    note(3, "groceries"),
                ),
            ),
        )
        assertEquals(listOf(3L), r.notes.map { it.id })
    }

    @Test fun cloud_drops_a_public_page_that_names_a_local_only_page_title() {
        val r = DreamGather.gather(
            input(
                true,
                pages = listOf(
                    page("hidden", tags = listOf("local-only"), title = "Project Nightjar", body = "plans"),
                    page("open", body = "see project nightjar for details"),
                    page("other"),
                ),
            ),
        )
        assertEquals(listOf("other"), r.wikiPages.map { it.slug })
    }

    @Test fun cloud_mask_values_include_records_pages_and_private_notes() {
        val v = DreamGather.cloudMaskValues(
            input(
                true,
                notes = listOf(note(1, "a private note text", isPrivate = true)),
                records = listOf(rec("b", tags = listOf("Local_Only"), text = "Secret Value")),
                pages = listOf(page("p", tags = listOf("local-only"), title = "Page Title", body = "Page body")),
                localOnlyValues = listOf("  Extra  "),
            ),
        )
        assertTrue(v.containsAll(listOf("secret value", "key.b", "page title", "page body", "a private note text", "extra")))
    }

    // M2: whitespace and Unicode variants.

    @Test fun masking_ignores_line_breaks_double_spaces_nbsp_and_unicode_forms() {
        val vals = listOf("my vault code")
        for (t in listOf(
            "my  vault\ncode", "my\u00A0vault code", "MY VAULT\u2028CODE", "ｍｙ vault code",
            "my vault\u200B code", "my \u202Evault code", "my\r\n\tvault   code",
        )) {
            assertTrue("kept: $t", DreamGather.gather(input(true, messages = listOf(msg(101, t)), localOnlyValues = vals)).messages.isEmpty())
        }
    }

    // B2: notes pinned from excluded messages.

    private fun pin(id: Long, source: Long?, text: String = "pinned $id") =
        DreamNote(id, text, "pin", false, after, sourceMessageId = source)

    @Test fun cloud_drops_a_public_pin_of_a_private_message() {
        val r = DreamGather.gather(
            input(
                true,
                notes = listOf(pin(1, 201, "the reply from private mode"), pin(2, 202)),
                sources = mapOf(201L to SourceFlags(true, null, 1, after), 202L to SourceFlags(false, null, 1, after)),
            ),
        )
        assertEquals(listOf(2L), r.notes.map { it.id })
        assertFalse(r.notes.any { it.text.contains("private mode") })
        assertEquals(1, r.excluded[DreamGather.EX_SOURCE_EXCLUDED])
    }

    @Test fun pins_of_on_device_only_pre_cutoff_and_no_dream_messages_are_dropped() {
        val sources = mapOf(
            201L to SourceFlags(false, LocalOnlyRows.MARKER, 1, after),
            203L to SourceFlags(false, null, 9, after),
            204L to SourceFlags(false, null, 1, after),
        )
        val notes = listOf(pin(1, 201), pin(2, cutoff), pin(3, 203), pin(4, 204), pin(5, null))
        val cloud = DreamGather.gather(input(true, notes = notes, noDream = setOf(9L), sources = sources))
        assertEquals(listOf(4L, 5L), cloud.notes.map { it.id })
        // On device, the on-device-only allowance brings back only the marked row's pin.
        val local = DreamGather.gather(input(false, notes = notes, noDream = setOf(9L), sources = sources, allowOnDeviceOnlyRows = true))
        assertEquals(listOf(1L, 4L, 5L), local.notes.map { it.id })
    }

    @Test fun a_pin_whose_source_message_is_gone_is_dropped_on_cloud_only() {
        val notes = listOf(pin(1, 555))
        val cloud = DreamGather.gather(input(true, notes = notes))
        assertTrue(cloud.notes.isEmpty())
        assertEquals(1, cloud.excluded[DreamGather.EX_SOURCE_MISSING])
        assertEquals(1, DreamGather.gather(input(false, notes = notes)).notes.size)
    }

    @Test
    fun unverified_records_and_pages_never_enter_a_pass() {
        for (cloud in listOf(true, false)) {
            val r = DreamGather.gather(input(
                cloud = cloud,
                records = listOf(rec("ok"), rec("raw", verified = false)),
                pages = listOf(page("ok"), page("raw", verified = false)),
            ))
            assertEquals(listOf("ok"), r.records.map { it.recordId })
            assertEquals(listOf("ok"), r.wikiPages.map { it.slug })
            assertEquals(2, r.excluded[DreamGather.EX_UNVERIFIED])
        }
    }

    @Test
    fun cloud_gather_drops_reasoning_and_tool_call_text() {
        val m = msg(101, "plain text").copy(reasoning = "thinking about $secret", toolCallsJson = "{\"result\":\"$secret\"}")
        val cloud = DreamGather.gather(input(cloud = true, messages = listOf(m)))
        assertEquals(1, cloud.messages.size)
        assertEquals(null, cloud.messages[0].reasoning)
        assertEquals(null, cloud.messages[0].toolCallsJson)
        assertFalse(cloud.messages.toString().contains(secret))
        val local = DreamGather.gather(input(cloud = false, messages = listOf(m)))
        assertEquals(m, local.messages.single())
    }

    @Test
    fun null_cutoff_refuses_to_gather() {
        val r = DreamGather.gather(fixture(cloud = false).copy(cutoffMessageId = null))
        assertEquals(DreamGather.REFUSED_NO_CUTOFF, r.refusedReason)
        assertTrue(r.messages.isEmpty() && r.reactions.isEmpty() && r.notes.isEmpty() && r.records.isEmpty() && r.wikiPages.isEmpty())
    }

    @Test fun an_expired_or_deleted_local_only_record_still_masks_a_cloud_pass_and_stays_out() {
        val expired = DreamRecord("r1", "user", "gate", "gate code 99812 east", tags = listOf("local-only"), expired = true, verified = true)
        val deleted = DreamRecord("r2", "user", "safe", "safe combo 30-21-7", tags = listOf("local-only"), active = false, verified = true)
        val r = DreamGather.gather(
            input(
                cloud = true,
                notes = listOf(note(1, "the gate code 99812 east works"), note(2, "safe combo 30-21-7 noted"), note(3, "plain")),
                records = listOf(expired, deleted),
            ),
        )
        assertEquals(listOf(3L), r.notes.map { it.id })
        assertTrue(r.records.isEmpty())
        assertEquals(2, r.excluded[DreamGather.EX_LOCAL_ONLY_VALUE])
    }

    @Test fun a_merged_note_inherits_the_exclusion_of_every_parent_source() {
        val merged = DreamNote(9, "merged text", "dream", false, after, lineageSourceIds = listOf(105, 106))
        val sources = mapOf(105L to SourceFlags(false, null, 1, after), 106L to SourceFlags(false, null, 2, after))
        // Session 2 marked no-dream after the merge: the merged note is dropped on both kinds of pass.
        for (cloud in listOf(true, false)) {
            val r = DreamGather.gather(input(cloud, notes = listOf(merged), noDream = setOf(2), sources = sources))
            assertTrue(r.notes.isEmpty())
            assertEquals(1, r.excluded[DreamGather.EX_SOURCE_EXCLUDED])
        }
        // A cleared parent source: cloud drops it as missing.
        val cleared = DreamGather.gather(input(true, notes = listOf(merged), sources = mapOf(105L to sources.getValue(105L))))
        assertEquals(1, cleared.excluded[DreamGather.EX_SOURCE_MISSING])
        assertEquals(listOf(9L), DreamGather.gather(input(true, notes = listOf(merged), sources = sources)).notes.map { it.id })
    }

    @Test fun the_masker_is_longest_first_unicode_aware_and_whole_word_for_short_values() {
        val m = DreamGather.masker(listOf("code", "Locker Code 7731", "418"))
        val out = m("LOCKER\u200B code \uFF17\uFF17\uFF13\uFF11 then 418, not 4182; code\nline")
        assertFalse(out.contains("7731"))
        assertFalse(out.contains(Regex("(?<!\\d)418(?!\\d)")))
        assertTrue(out.contains("4182"))
        assertTrue(out.contains("\n"))
        assertEquals("[masked] then [masked], not 4182; [masked]\nline", out)
    }
}
