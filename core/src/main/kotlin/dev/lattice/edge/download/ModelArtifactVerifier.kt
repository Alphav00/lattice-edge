package dev.lattice.edge.download

import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Pure verification helpers for downloaded and imported model files (#128).
 *
 * Guards against HTML error pages saved in place of binary weights, size mismatches,
 * and SHA-256 hash mismatches without depending on Android framework types.
 */
object ModelArtifactVerifier {
    const val MISMATCH_MESSAGE = "Download didn't match"
    private const val SHA256_HEX_LEN = 64
    private val HEX_CHARS = Regex("^[0-9a-fA-F]{64}$")

    /** Normalizes a SHA-256 digest to lowercase 64-char hex, or null if malformed. */
    fun normalizeSha256(raw: String?): String? {
        val trimmed = raw?.trim()?.removePrefix("sha256:")?.removePrefix("SHA256:")?.trim()
            ?: return null
        if (trimmed.length != SHA256_HEX_LEN || !HEX_CHARS.matches(trimmed)) return null
        return trimmed.lowercase(Locale.ROOT)
    }

    /** Formats a raw digest byte array as a lowercase 64-character hex string. */
    fun toHex(digest: ByteArray): String {
        val out = CharArray(digest.size * 2)
        val digits = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = digits[v ushr 4]
            out[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(out)
    }

    /** Computes lowercase hex SHA-256 over [stream] without closing [stream]. */
    fun sha256Hex(stream: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            if (n > 0) md.update(buf, 0, n)
        }
        return toHex(md.digest())
    }

    /** Computes lowercase hex SHA-256 over a byte array. */
    fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return toHex(md.digest(bytes))
    }

    /**
     * Detects HTML/XML error or landing pages saved instead of a binary model payload.
     * Inspects leading non-whitespace characters and common HTML markers in the sample.
     */
    fun looksLikeHtml(sample: ByteArray): Boolean {
        if (sample.isEmpty()) return false
        val text = sample.decodeToString().trimStart()
        if (text.isEmpty()) return false
        val lower = text.lowercase(Locale.ROOT)
        return lower.startsWith("<!doctype html") ||
            lower.startsWith("<html") ||
            lower.startsWith("<head") ||
            lower.startsWith("<body") ||
            lower.startsWith("<?xml") ||
            "<html" in lower ||
            "<head>" in lower ||
            "<body>" in lower ||
            "<title>" in lower
    }

    sealed interface VerifyOutcome {
        data class Verified(
            val sha256: String,
            val actualSize: Long,
            val entry: ModelAllowlistEntry,
        ) : VerifyOutcome

        /** File was not present in the allowlist (e.g. user-imported file); carries computed hash. */
        data class Unverified(
            val sha256: String,
            val actualSize: Long,
            val reason: String,
        ) : VerifyOutcome

        /** Integrity failure (HTML body, size mismatch, or SHA-256 mismatch); must reject replacement. */
        data class Failed(
            val actualSha256: String?,
            val actualSize: Long,
            val reason: String,
            val userMessage: String = MISMATCH_MESSAGE,
        ) : VerifyOutcome
    }

    /**
     * Verifies an allowlisted artifact against its pinned [entry] size and SHA-256 digest.
     * If [headerSample] is provided, rejects HTML error payloads even before or alongside hash checks.
     */
    fun verifyAllowlisted(
        entry: ModelAllowlistEntry,
        actualSize: Long,
        actualSha256: String,
        headerSample: ByteArray? = null,
    ): VerifyOutcome {
        val normActual = normalizeSha256(actualSha256)
            ?: return VerifyOutcome.Failed(
                actualSha256 = actualSha256,
                actualSize = actualSize,
                reason = "Invalid computed SHA-256 digest",
            )
        val normExpected = normalizeSha256(entry.sha256)
            ?: return VerifyOutcome.Failed(
                actualSha256 = normActual,
                actualSize = actualSize,
                reason = "Allowlist entry missing valid pinned SHA-256",
            )
        if (headerSample != null && looksLikeHtml(headerSample)) {
            return VerifyOutcome.Failed(
                actualSha256 = normActual,
                actualSize = actualSize,
                reason = "Payload looks like HTML instead of model binary",
            )
        }
        if (entry.size <= 0) {
            return VerifyOutcome.Failed(
                actualSha256 = normActual,
                actualSize = actualSize,
                reason = "Allowlist entry has no pinned size",
            )
        }
        if (actualSize != entry.size) {
            return VerifyOutcome.Failed(
                actualSha256 = normActual,
                actualSize = actualSize,
                reason = "Size mismatch: expected ${entry.size} bytes, got $actualSize",
            )
        }
        if (!MessageDigest.isEqual(normActual.toByteArray(Charsets.US_ASCII), normExpected.toByteArray(Charsets.US_ASCII))) {
            return VerifyOutcome.Failed(
                actualSha256 = normActual,
                actualSize = actualSize,
                reason = "SHA-256 mismatch (expected $normExpected, actual $normActual)",
            )
        }
        return VerifyOutcome.Verified(
            sha256 = normActual,
            actualSize = actualSize,
            entry = entry,
        )
    }

    /**
     * Evaluates a file (such as a user-selected import) against an optional [allowlist].
     * If a matching allowlist entry exists (by URL or SHA-256), enforces pinned size & hash;
     * otherwise returns [VerifyOutcome.Unverified] with the computed digest and size.
     */
    fun verifyOrMarkUnverified(
        allowlist: ModelAllowlist,
        actualSize: Long,
        actualSha256: String,
        sourceUrl: String? = null,
        headerSample: ByteArray? = null,
    ): VerifyOutcome {
        val matched = sourceUrl?.let { allowlist.findByUrl(it) }
            ?: allowlist.findBySha256(actualSha256)
        if (matched != null) {
            return verifyAllowlisted(matched, actualSize, actualSha256, headerSample)
        }
        if (headerSample != null && looksLikeHtml(headerSample)) {
            return VerifyOutcome.Failed(
                actualSha256 = normalizeSha256(actualSha256) ?: actualSha256,
                actualSize = actualSize,
                reason = "Payload looks like HTML instead of model binary",
            )
        }
        val normHash = normalizeSha256(actualSha256) ?: actualSha256
        return VerifyOutcome.Unverified(
            sha256 = normHash,
            actualSize = actualSize,
            reason = "Not in model allowlist",
        )
    }
}
