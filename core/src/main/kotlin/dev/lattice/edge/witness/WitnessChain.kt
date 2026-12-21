package dev.lattice.edge.witness

import dev.lattice.edge.hash.Hashing

/**
 * One thing HexCore tried or finished, by words and numbers only (HP-01 Witness). It holds no content: no screen
 * text, typed text, node text or message bodies. A target is a role plus a salted hash of its label ([WitnessChain.target]).
 */
data class WitnessEvent(
    val atMillis: Long,
    /** Package of the app acted in, or "-". */
    val app: String,
    /** What was attempted: tap, type, scroll, back, open, stop, refuse. */
    val action: String,
    /** The step's place in the approved plan; 1 for the single-tap test. */
    val step: Int,
    /** The approval this ran under (the plan's hash once plans exist); a word for the single-tap test. */
    val approval: String,
    /** attempted, done, failed, stopped or refused. */
    val outcome: String,
    /** Why, in our own words (an enum's words, never screen text). */
    val reason: String,
    /** [WitnessChain.target], or "-". */
    val target: String,
)

/**
 * The tamper-evident chain behind Witness: H_n = SHA-256(H_(n-1) + canonical(seq, E_n)), starting from a genesis
 * hash fixed per install by a random salt. One changed byte in any line breaks that line's hash and every later one.
 * A local chain proves edits after the fact are detectable; it does not stop someone who can rebuild the whole file
 * (signed checkpoints narrow that, and the UI says so).
 */
object WitnessChain {
    private const val SEP = '\t'
    private const val FIELDS = 9

    fun genesis(salt: String): String = Hashing.sha256Hex("lattice-witness-genesis|$salt")

    /** Role plus the first 12 hex characters of SHA-256(salt + label): the same label gives the same tag within an install, and reveals nothing across installs. */
    fun target(salt: String, role: String, label: String): String = "${clean(role)}:${Hashing.sha256x12(salt + "|" + label)}"

    private fun clean(s: String): String = s.replace(SEP, ' ').replace('\n', ' ').replace('\r', ' ').take(80)

    internal fun canonical(seq: Long, e: WitnessEvent): String =
        listOf(seq.toString(), e.atMillis.toString(), clean(e.app), clean(e.action), e.step.toString(), clean(e.approval), clean(e.outcome), clean(e.reason), clean(e.target))
            .joinToString(SEP.toString())

    fun hashOf(prev: String, seq: Long, e: WitnessEvent): String = Hashing.sha256Hex(prev + "|" + canonical(seq, e))

    /** One stored line: the canonical fields, then the hash. */
    fun encode(seq: Long, e: WitnessEvent, hash: String): String = canonical(seq, e) + SEP + hash

    data class Parsed(val seq: Long, val event: WitnessEvent, val hash: String)

    fun decode(line: String): Parsed? {
        val p = line.split(SEP)
        if (p.size != FIELDS + 1) return null
        val seq = p[0].toLongOrNull() ?: return null
        val at = p[1].toLongOrNull() ?: return null
        val step = p[4].toIntOrNull() ?: return null
        return Parsed(seq, WitnessEvent(at, p[2], p[3], step, p[5], p[6], p[7], p[8]), p[9])
    }

    /** [ok] when every line parses, counts up from 1 and hashes to what it claims. [brokenAt] is the 1-based line that failed. */
    data class Verification(val ok: Boolean, val checked: Int, val brokenAt: Int? = null, val head: String? = null)

    fun verify(salt: String, lines: List<String>): Verification {
        var prev = genesis(salt)
        var expectedSeq = 1L
        for ((i, line) in lines.withIndex()) {
            val p = decode(line) ?: return Verification(false, i, i + 1)
            if (p.seq != expectedSeq || hashOf(prev, p.seq, p.event) != p.hash) return Verification(false, i, i + 1)
            prev = p.hash
            expectedSeq++
        }
        return Verification(true, lines.size, null, prev)
    }
}
