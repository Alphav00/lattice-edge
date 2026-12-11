package dev.lattice.edge.hash

import java.security.MessageDigest
import java.nio.charset.StandardCharsets

/**
 * One SHA-256 implementation for the whole project.
 *
 * The digest itself was written out four times (the IME macro hashes, the dream proposal identity, the
 * Horus trust anchors and the memory canonicalizer) and the short 12-character variant twice more. All
 * of them hash the same way and agree on the output; they only differed in how the bytes were turned
 * into hex, and two of the short variants took the first six raw bytes while the others took the first
 * twelve hex characters. Both spellings give the same 12 characters, so one helper covers every call.
 */
object Hashing {
    /** Raw SHA-256 digest of [bytes]. */
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Lower-case hex SHA-256 of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String = sha256(bytes).joinToString("") { "%02x".format(it) }

    /** Lower-case hex SHA-256 of [text], encoded as UTF-8. */
    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(StandardCharsets.UTF_8))

    /**
     * The first 12 hex characters of the SHA-256 of [text]. This is the `sha256_12` stamp the Lattice
     * STAMP format and the audit receipts use: 12 lower-case hex characters of the digest.
     */
    fun sha256x12(text: String): String = sha256Hex(text).take(12)

    /** The first 12 hex characters of the SHA-256 of [bytes]. */
    fun sha256x12(bytes: ByteArray): String = sha256Hex(bytes).take(12)
}

/**
 * The hex SHA-256 of a UTF-8 string. This is the spelling the saved prompts and custom macros hash
 * their bodies with; it lived in the `ime` package, but it is not IME-specific, so it sits here.
 */
fun sha256(s: String): String = Hashing.sha256Hex(s)
