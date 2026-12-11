package dev.lattice.edge.download

import java.io.InputStream
import java.security.MessageDigest

/** Result of reading the checked-in model allowlist asset (#128). Never silently empty on error. */
sealed interface AllowlistLoad {
    data class Loaded(val allowlist: ModelAllowlist) : AllowlistLoad

    /** The asset was missing, unreadable or malformed. Callers must fail closed. */
    data class Unavailable(val reason: String) : AllowlistLoad

    companion object {
        const val UNAVAILABLE_MESSAGE = "Model allowlist unavailable, cannot verify download"

        /** Reads and parses the allowlist via [readText]; any IO or parse error becomes [Unavailable]. */
        fun from(readText: () -> String): AllowlistLoad =
            try {
                Loaded(ModelAllowlist.parse(readText()))
            } catch (e: Exception) {
                Unavailable(e.message ?: e.javaClass.simpleName)
            }
    }
}

/**
 * Streaming SHA-256 plus a short header sample, shared by the download worker and importer (#128).
 * Bytes already on disk from an earlier attempt are fed through [seed] so a resumed download
 * hashes the whole file, not just the new range.
 */
class StreamingArtifactHasher(private val sampleLimit: Int = 256) {
    private val digest = MessageDigest.getInstance("SHA-256")
    var headerSample: ByteArray = ByteArray(0)
        private set
    var bytes: Long = 0L
        private set

    fun update(buf: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        digest.update(buf, off, len)
        if (headerSample.size < sampleLimit) {
            val take = minOf(len, sampleLimit - headerSample.size)
            headerSample += buf.copyOfRange(off, off + take)
        }
        bytes += len
    }

    /** Feeds all of [prior] into the hash. IO errors propagate; nothing is marked verified. */
    fun seed(prior: InputStream) {
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = prior.read(buf)
            if (n < 0) break
            update(buf, 0, n)
        }
    }

    fun sha256Hex(): String = ModelArtifactVerifier.toHex(digest.digest())
}

/** Pure accept/reject decisions for downloaded and imported model files (#128). */
object ModelVerificationDecision {
    sealed interface Decision {
        /** A pinned allowlist entry matched size and SHA-256. */
        data class AcceptPinned(val sha256: String) : Decision

        /** No pin exists for this file; accepted but must be labelled as not pinned. */
        data class AcceptUnpinned(val sha256: String) : Decision

        /** Reject: the caller must delete the partial file and report [userMessage]. */
        data class Reject(val userMessage: String, val reason: String) : Decision
    }

    /** Decision for a catalogue/URL download matched by [url] or file [name]. */
    fun forDownload(
        load: AllowlistLoad,
        url: String,
        name: String,
        actualSize: Long,
        actualSha256: String,
        headerSample: ByteArray,
    ): Decision {
        if (ModelArtifactVerifier.looksLikeHtml(headerSample)) {
            return Decision.Reject(ModelArtifactVerifier.MISMATCH_MESSAGE, "Payload looks like HTML")
        }
        val allowlist = when (load) {
            is AllowlistLoad.Unavailable ->
                return Decision.Reject(AllowlistLoad.UNAVAILABLE_MESSAGE, load.reason)
            is AllowlistLoad.Loaded -> load.allowlist
        }
        val entry = allowlist.findByUrl(url) ?: allowlist.findByName(name)
            ?: return Decision.AcceptUnpinned(ModelArtifactVerifier.normalizeSha256(actualSha256) ?: actualSha256)
        return fromOutcome(ModelArtifactVerifier.verifyAllowlisted(entry, actualSize, actualSha256, headerSample))
    }

    /** Decision for a user-picked import, matched by SHA-256 only. */
    fun forImport(
        load: AllowlistLoad,
        actualSize: Long,
        actualSha256: String,
        headerSample: ByteArray,
    ): Decision {
        val allowlist = when (load) {
            is AllowlistLoad.Unavailable ->
                return Decision.Reject(AllowlistLoad.UNAVAILABLE_MESSAGE, load.reason)
            is AllowlistLoad.Loaded -> load.allowlist
        }
        return fromOutcome(
            ModelArtifactVerifier.verifyOrMarkUnverified(
                allowlist = allowlist,
                actualSize = actualSize,
                actualSha256 = actualSha256,
                headerSample = headerSample,
            ),
        )
    }

    private fun fromOutcome(outcome: ModelArtifactVerifier.VerifyOutcome): Decision = when (outcome) {
        is ModelArtifactVerifier.VerifyOutcome.Verified -> Decision.AcceptPinned(outcome.sha256)
        is ModelArtifactVerifier.VerifyOutcome.Unverified -> Decision.AcceptUnpinned(outcome.sha256)
        is ModelArtifactVerifier.VerifyOutcome.Failed -> Decision.Reject(outcome.userMessage, outcome.reason)
    }

    /** Honest status label: "Verified" only when a pinned hash matched. */
    fun label(pinned: Boolean, sha256: String?): String {
        val short = sha256?.take(12)
        val base = if (pinned) "Verified" else "Downloaded (not pinned)"
        return if (short.isNullOrEmpty()) base else "$base (sha256: $short)"
    }
}
