package dev.lattice.edge.dream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProposalIdentityTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day

    @Test fun payload_is_normalised_before_hashing() {
        val a = ProposalIdentity.identityHash(ProposalKind.EMOJI_MEANING, "x", "  Good   JOB \n")
        val b = ProposalIdentity.identityHash(ProposalKind.EMOJI_MEANING, "x", "good job")
        assertEquals(a, b)
        assertNotEquals(a, ProposalIdentity.identityHash(ProposalKind.EMOJI_MEANING, "x", "great job"))
        assertNotEquals(a, ProposalIdentity.identityHash(ProposalKind.NOTE_DROP, "x", "good job"))
        assertNotEquals(a, ProposalIdentity.identityHash(ProposalKind.EMOJI_MEANING, "y", "good job"))
    }

    @Test fun hash_has_kind_target_and_sha256() {
        val h = ProposalIdentity.identityHash(ProposalKind.NOTE_DROP, "3", "stale")
        val parts = h.split("|")
        assertEquals(3, parts.size)
        assertEquals("NOTE_DROP", parts[0])
        assertEquals("3", parts[1])
        assertEquals(64, parts[2].length)
        assertTrue(parts[2].all { it in "0123456789abcdef" })
        // sha256 of "abc"
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ProposalIdentity.sha256Hex("abc"))
    }

    @Test fun note_target_is_sorted_and_distinct() {
        assertEquals("2,9", ProposalIdentity.noteTarget(listOf(9L, 2L, 9L)))
    }

    private fun cand(payload: String = "p", target: String = "t") =
        NewProposal(ProposalKind.NOTE_DROP, target, ProposalIdentity.identityHash(ProposalKind.NOTE_DROP, target, payload))

    private fun past(status: String, c: NewProposal = cand(), decidedAt: Long? = null) =
        PastProposal(c.kind, c.targetKey, c.identityHash, status, decidedAt)

    @Test fun nothing_past_means_allowed() {
        assertNull(RejectionRule.check(cand(), emptyList(), null, now))
    }

    @Test fun identical_pending_is_a_duplicate() {
        assertEquals(BlockReason.DUPLICATE_PENDING, RejectionRule.check(cand(), listOf(past(ProposalStatus.PENDING)), null, now))
    }

    @Test fun identical_rejection_blocks_for_30_days_even_with_new_evidence() {
        val p = listOf(past(ProposalStatus.REJECTED, decidedAt = now - 29 * day))
        assertEquals(BlockReason.IDENTICAL_REJECTED_RECENTLY, RejectionRule.check(cand(), p, now, now))
        // At 30 days the identical block ends; with newer evidence it may come back.
        val old = listOf(past(ProposalStatus.REJECTED, decidedAt = now - 30 * day))
        assertNull(RejectionRule.check(cand(), old, now - 1, now))
    }

    @Test fun same_kind_and_target_stays_blocked_until_newer_evidence() {
        val old = listOf(past(ProposalStatus.REJECTED, decidedAt = now - 60 * day))
        val other = cand(payload = "different wording")
        assertEquals(BlockReason.NO_NEW_EVIDENCE_SINCE_REJECTION, RejectionRule.check(other, old, null, now))
        assertEquals(BlockReason.NO_NEW_EVIDENCE_SINCE_REJECTION, RejectionRule.check(other, old, now - 60 * day, now))
        assertEquals(BlockReason.NO_NEW_EVIDENCE_SINCE_REJECTION, RejectionRule.check(other, old, now - 61 * day, now))
        assertNull(RejectionRule.check(other, old, now - 60 * day + 1, now))
    }

    @Test fun a_different_target_or_kind_is_not_blocked() {
        val p = listOf(past(ProposalStatus.REJECTED, decidedAt = now - day))
        assertNull(RejectionRule.check(cand(target = "other"), p, null, now))
        val otherKind = NewProposal(ProposalKind.NOTE_MERGE, "t", "NOTE_MERGE|t|x")
        assertNull(RejectionRule.check(otherKind, p, null, now))
    }

    @Test fun accepted_or_applied_history_does_not_block() {
        val p = listOf(past(ProposalStatus.APPLIED, decidedAt = now - day), past(ProposalStatus.ACCEPTED, decidedAt = now - day), past(ProposalStatus.UNDONE))
        assertNull(RejectionRule.check(cand(), p, null, now))
    }

    @Test fun the_newest_rejection_sets_the_evidence_bar() {
        val c = cand(payload = "new")
        val p = listOf(
            past(ProposalStatus.REJECTED, cand("a"), decidedAt = now - 90 * day),
            past(ProposalStatus.REJECTED, cand("b"), decidedAt = now - 40 * day),
        )
        assertEquals(BlockReason.NO_NEW_EVIDENCE_SINCE_REJECTION, RejectionRule.check(c, p, now - 50 * day, now))
        assertNull(RejectionRule.check(c, p, now - 39 * day, now))
    }

    @Test fun another_pending_proposal_for_the_same_target_is_a_duplicate() {
        val other = NewProposal(cand().kind, cand().targetKey, "different-hash")
        assertEquals(BlockReason.DUPLICATE_PENDING, RejectionRule.check(cand(), listOf(past(ProposalStatus.PENDING, other)), null, now))
        val otherTarget = NewProposal(cand().kind, cand().targetKey + "x", "different-hash")
        assertNull(RejectionRule.check(cand(), listOf(past(ProposalStatus.PENDING, otherTarget)), null, now))
    }

    @Test fun unicode_spaces_normalise_like_ascii_spaces() {
        assertEquals(ProposalIdentity.normalisePayload("a b"), ProposalIdentity.normalisePayload("a\u00A0\u2003b"))
    }
}
