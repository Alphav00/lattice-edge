package dev.lattice.edge.pilot

import dev.lattice.edge.witness.WitnessChain
import dev.lattice.edge.witness.WitnessEvent
import java.io.File
import java.security.SecureRandom

/**
 * The Witness file for Hex Pilot (HP-01): one hash-chained line per attempt, kept on the phone only, holding
 * no content (see [WitnessEvent]). The first line is `SALT<TAB>hex`, fixed per install. Fails closed: when a line
 * cannot be written, [append] returns false and the pilot must not act, so no action is ever missing from the
 * record (hard failure F3). Signed checkpoints are the next slice; until then the chain alone detects edits but not a cut-off tail.
 */
class WitnessLog(private val file: File) {
    private var salt: String? = null
    private var prev: String = ""
    private var seq: Long = 0

    private fun load() {
        if (salt != null) return
        if (!file.exists() || file.length() == 0L) {
            val s = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            file.parentFile?.mkdirs()
            file.writeText("SALT\t$s\n")
        }
        val lines = file.readLines()
        val s = lines.first().removePrefix("SALT\t")
        salt = s
        prev = WitnessChain.genesis(s)
        seq = 0
        lines.drop(1).mapNotNull { WitnessChain.decode(it) }.lastOrNull()?.let { prev = it.hash; seq = it.seq }
    }

    /** The install's salt, for [WitnessChain.target] and verification. */
    @Synchronized fun salt(): String { load(); return salt!! }

    /** Appends [e] and returns its sequence number, or null when it could not be written (the caller must then not act). */
    @Synchronized fun append(e: WitnessEvent): Long? = runCatching {
        load()
        if (file.length() > MAX_BYTES) return null
        val n = seq + 1
        val h = WitnessChain.hashOf(prev, n, e)
        file.appendText(WitnessChain.encode(n, e, h) + "\n")
        prev = h
        seq = n
        n
    }.getOrNull()

    /** Checks the whole file against its own chain. */
    @Synchronized fun verify(): WitnessChain.Verification = runCatching {
        load()
        WitnessChain.verify(salt!!, file.readLines().drop(1))
    }.getOrElse { WitnessChain.Verification(false, 0, 1) }

    private companion object {
        const val MAX_BYTES = 512L * 1024
    }
}
