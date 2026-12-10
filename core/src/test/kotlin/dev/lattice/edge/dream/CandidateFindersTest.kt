package dev.lattice.edge.dream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateFindersTest {
    private val day = 24L * 60 * 60 * 1000
    private val up = "👍"
    private val fire = "🔥"

    private fun reactions(emoji: String, messageIds: List<Long>, startId: Long = 1, at: Long = 10) =
        messageIds.mapIndexed { i, m -> DreamReaction(startId + i, m, emoji, at + i) }

    @Test fun emoji_needs_five_reactions_on_three_replies() {
        val enough = reactions(up, listOf(1, 1, 2, 3, 4))
        val c = CandidateFinders.emojiMeaning(enough, emptySet())
        assertEquals(1, c.size)
        assertEquals(up, c[0].emoji)
        assertEquals(5, c[0].reactionCount)
        assertEquals(4, c[0].replyCount)
        assertEquals(listOf(1L, 2L, 3L, 4L), c[0].messageIds)
        assertEquals(14L, c[0].latestEvidenceAt)
    }

    @Test fun four_reactions_or_two_replies_are_not_enough() {
        assertTrue(CandidateFinders.emojiMeaning(reactions(up, listOf(1, 2, 3, 4)), emptySet()).isEmpty())
        assertTrue(CandidateFinders.emojiMeaning(reactions(up, listOf(1, 1, 1, 2, 2, 2)), emptySet()).isEmpty())
        assertEquals(1, CandidateFinders.emojiMeaning(reactions(up, listOf(1, 1, 1, 2, 3)), emptySet()).size)
    }

    @Test fun variation_selectors_count_as_one_emoji_and_known_ones_are_skipped() {
        val heartPlain = "❤"
        val heartVs = "❤️"
        val rs = reactions(heartPlain, listOf(1, 2, 3)) + reactions(heartVs, listOf(4, 5), startId = 10)
        val c = CandidateFinders.emojiMeaning(rs, emptySet())
        assertEquals(1, c.size)
        assertEquals(5, c[0].reactionCount)
        assertTrue(CandidateFinders.emojiMeaning(rs, setOf(heartVs)).isEmpty())
    }

    @Test fun emoji_order_and_limit() {
        val rs = reactions(up, listOf(1, 2, 3, 4, 5, 6)) + reactions(fire, listOf(1, 2, 3, 4, 5), startId = 100)
        val c = CandidateFinders.emojiMeaning(rs, emptySet())
        assertEquals(listOf(up, fire), c.map { it.emoji })
        assertEquals(listOf(up), CandidateFinders.emojiMeaning(rs, emptySet(), limit = 1).map { it.emoji })
    }

    private fun note(id: Long, text: String, source: String = "tool", isPrivate: Boolean = false, createdAt: Long = 0, deletedAt: Long? = null) =
        DreamNote(id, text, source, isPrivate, createdAt, deletedAt = deletedAt)

    @Test fun exact_duplicates_after_normalisation() {
        val p = CandidateFinders.duplicateNotePairs(listOf(note(1, "Buy  Milk!"), note(2, "buy milk"), note(3, "walk the dog")))
        assertEquals(1, p.size)
        assertEquals(NoteMatch.EXACT, p[0].match)
        assertEquals(1L, p[0].older.id)
        assertEquals(2L, p[0].newer.id)
    }

    @Test fun near_duplicates_need_jaccard_of_point_eight() {
        // 4 shared of 5 distinct tokens = 0.8
        val a = note(1, "call the dentist about next week")
        val b = note(2, "call the dentist about next")
        assertEquals(5.0 / 6.0, CandidateFinders.jaccard(CandidateFinders.tokens(a.text), CandidateFinders.tokens(b.text)), 1e-9)
        assertEquals(NoteMatch.NEAR, CandidateFinders.duplicateNotePairs(listOf(a, b))[0].match)
        // 3 of 5 = 0.6: not a pair.
        val c = note(3, "call the dentist now")
        assertTrue(CandidateFinders.duplicateNotePairs(listOf(a, c)).isEmpty())
        // Exactly 0.8: 4 shared, union 5.
        val d = note(4, "one two three four")
        val e = note(5, "one two three four five")
        assertEquals(0.8, CandidateFinders.jaccard(CandidateFinders.tokens(d.text), CandidateFinders.tokens(e.text)), 1e-9)
        assertEquals(1, CandidateFinders.duplicateNotePairs(listOf(d, e)).size)
    }

    @Test fun a_note_is_in_one_pair_only_and_deleted_or_empty_notes_are_skipped() {
        val notes = listOf(
            note(1, "same text"), note(2, "same text"), note(3, "same text"),
            note(4, "gone text", deletedAt = 5), note(5, "gone text"),
            note(6, "!!!"), note(7, "???"),
        )
        val p = CandidateFinders.duplicateNotePairs(notes)
        assertEquals(1, p.size)
        assertEquals(setOf(1L, 2L), setOf(p[0].older.id, p[0].newer.id))
    }

    @Test fun promote_picks_old_live_public_pin_notes() {
        val now = 100 * day
        val notes = listOf(
            note(1, "old pin", source = "pin", createdAt = now - 20 * day),
            note(2, "new pin", source = "pin", createdAt = now - 3 * day),
            note(3, "old tool note", source = "tool", createdAt = now - 40 * day),
            note(4, "old private pin", source = "pin", isPrivate = true, createdAt = now - 40 * day),
            note(5, "old deleted pin", source = "pin", createdAt = now - 40 * day, deletedAt = now - day),
            note(6, "already promoted", source = "pin", createdAt = now - 40 * day),
            note(7, "exactly 14 days", source = "pin", createdAt = now - 14 * day),
            note(8, "  ", source = "pin", createdAt = now - 40 * day),
        )
        val c = CandidateFinders.promotePinned(notes, now, alreadyPromoted = setOf(6L))
        assertEquals(listOf(1L, 7L), c.map { it.note.id })
        assertEquals(20L, c[0].ageDays)
        assertEquals(listOf(1L), CandidateFinders.promotePinned(notes, now, minAgeDays = 15, alreadyPromoted = setOf(6L)).map { it.note.id })
        assertEquals(1, CandidateFinders.promotePinned(notes, now, alreadyPromoted = setOf(6L), limit = 1).size)
    }

    @Test fun a_private_note_is_never_paired_with_a_public_one() {
        val pub = note(1, "the door code is in the drawer")
        val priv = note(2, "the door code is in the drawer", isPrivate = true)
        assertTrue(CandidateFinders.duplicateNotePairs(listOf(pub, priv)).isEmpty())
        val priv2 = note(3, "the door code is in the drawer", isPrivate = true)
        val p = CandidateFinders.duplicateNotePairs(listOf(pub, priv, priv2))
        assertEquals(listOf(2L to 3L), p.map { it.older.id to it.newer.id })
    }

    @Test fun promote_title_is_the_first_line_cut() {
        assertEquals("First line", CandidateFinders.promoteTitle("\n  First line  \nsecond"))
        assertEquals("", CandidateFinders.promoteTitle("   "))
        assertEquals(ProposalLineParser.PROMOTE_TITLE_MAX_CHARS, CandidateFinders.promoteTitle("y".repeat(500)).length)
    }
}
