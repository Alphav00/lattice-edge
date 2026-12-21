package dev.lattice.edge.dream

import dev.lattice.edge.hash.Hashing
import java.text.Normalizer
import java.util.Locale

/** Proposal kinds stored in memory_proposals.kind. The first build proposes only these four. */
object ProposalKind {
    const val EMOJI_MEANING = "EMOJI_MEANING"
    const val NOTE_MERGE = "NOTE_MERGE"
    const val NOTE_DROP = "NOTE_DROP"
    const val PROMOTE_TO_WIKI = "PROMOTE_TO_WIKI"

    /** A fact about the user formed while chatting ([MemoryFormation]); becomes memory only when Chi keeps it. */
    const val MEMORY_FACT = "MEMORY_FACT"

    val ALL: List<String> = listOf(EMOJI_MEANING, NOTE_MERGE, NOTE_DROP, PROMOTE_TO_WIKI, MEMORY_FACT)
}

/** Proposal statuses stored in memory_proposals.status. */
object ProposalStatus {
    const val PENDING = "PENDING"
    const val ACCEPTED = "ACCEPTED"
    const val EDITED_ACCEPTED = "EDITED_ACCEPTED"
    const val REJECTED = "REJECTED"
    const val APPLIED = "APPLIED"
    const val UNDONE = "UNDONE"
    const val EXPIRED = "EXPIRED"
    const val DISCARDED = "DISCARDED"
}

/** Run triggers stored in dream_runs.trigger. */
object DreamTrigger {
    const val NIGHTLY = "NIGHTLY"
    const val MANUAL = "MANUAL"
}

/** Run outcomes stored in dream_runs.outcome. */
object DreamOutcome {
    const val COMPLETED = "COMPLETED"
    const val CANCELLED_BY_CHAT = "CANCELLED_BY_CHAT"
    const val TIMED_OUT = "TIMED_OUT"
    const val FAILED = "FAILED"
    /** Cancelled by the user, a lost constraint or the system (errorText says which), not by a chat. */
    const val CANCELLED = "CANCELLED"
    /** The gate or the lease refused before any text was read; errorText holds the refusal. */
    const val REFUSED = "REFUSED"
}

/**
 * The identity of a proposal: kind, target and a sha256 of the normalised payload, so the same idea
 * proposed twice (in another wording of whitespace or case) is recognised.
 */
object ProposalIdentity {
    private val WHITESPACE = Regex("[\\s\\p{Z}]+")

    /** [payload] in NFC, trimmed, lower case, every run of whitespace one space. */
    fun normalisePayload(payload: String): String =
        WHITESPACE.replace(Normalizer.normalize(payload, Normalizer.Form.NFC).trim(), " ").lowercase(Locale.ROOT)

    fun sha256Hex(text: String): String = Hashing.sha256Hex(text)

    /** The target of a proposal about notes: the ids sorted, comma separated. */
    fun noteTarget(ids: Collection<Long>): String = ids.distinct().sorted().joinToString(",")

    /** `kind|targetKey|sha256(normalised payload)`; the target is trimmed only, never case-folded. */
    fun identityHash(kind: String, targetKey: String, payload: String): String =
        kind + "|" + targetKey.trim() + "|" + sha256Hex(normalisePayload(payload))
}

/** A proposal made earlier, as the rejection rule needs it. */
data class PastProposal(
    val kind: String,
    val targetKey: String,
    val identityHash: String,
    val status: String,
    val decidedAt: Long? = null,
)

/** A proposal about to be made. */
data class NewProposal(val kind: String, val targetKey: String, val identityHash: String)

enum class BlockReason {
    /** The same proposal, or another one for the same kind and target, is already waiting for review. */
    DUPLICATE_PENDING,

    /** The identical proposal was rejected less than 30 days ago. */
    IDENTICAL_REJECTED_RECENTLY,

    /** The same kind and target was rejected and no newer evidence exists. */
    NO_NEW_EVIDENCE_SINCE_REJECTION,
}

/**
 * Whether a new proposal may be made again after Chi rejected one (design: Phase 3 requirements).
 * A REJECTED proposal blocks the identical identityHash for [IDENTICAL_BLOCK_MILLIS], and blocks the
 * same kind and target until evidence newer than its decidedAt exists.
 */
object RejectionRule {
    const val IDENTICAL_BLOCK_MILLIS: Long = 30L * 24 * 60 * 60 * 1000

    /**
     * Null when [candidate] may be proposed. [latestEvidenceAt] is the newest evidence time (a reaction,
     * message or note) for the candidate's target; null means none is known, which keeps the block.
     */
    fun check(candidate: NewProposal, past: List<PastProposal>, latestEvidenceAt: Long?, now: Long): BlockReason? {
        if (past.any {
                it.status == ProposalStatus.PENDING &&
                    (it.identityHash == candidate.identityHash || (it.kind == candidate.kind && it.targetKey.trim() == candidate.targetKey.trim()))
            }
        ) {
            return BlockReason.DUPLICATE_PENDING
        }
        val rejected = past.filter { it.status == ProposalStatus.REJECTED }
        val identical = rejected.filter { it.identityHash == candidate.identityHash }
        if (identical.any { r -> r.decidedAt?.let { now - it < IDENTICAL_BLOCK_MILLIS } ?: true }) {
            return BlockReason.IDENTICAL_REJECTED_RECENTLY
        }
        val sameTarget = rejected.filter { it.kind == candidate.kind && it.targetKey.trim() == candidate.targetKey.trim() }
        val lastDecision = sameTarget.mapNotNull { it.decidedAt }.maxOrNull()
        if (sameTarget.isNotEmpty() && (lastDecision == null || latestEvidenceAt == null || latestEvidenceAt <= lastDecision)) {
            return BlockReason.NO_NEW_EVIDENCE_SINCE_REJECTION
        }
        return null
    }
}
