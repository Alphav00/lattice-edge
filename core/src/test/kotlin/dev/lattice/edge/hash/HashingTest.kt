package dev.lattice.edge.hash

import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest
import java.nio.charset.StandardCharsets

/**
 * Proves the shared [Hashing] helpers give the same bytes as the per-module implementations they
 * replaced. The old spellings were written out four times; each one is reproduced here exactly as
 * it was before the consolidation, and every input must agree.
 */
class HashingTest {
    /** The old `ime.sha256`: hex of the digest, via String.format. */
    private fun oldSha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** The old `ProposalIdentity.sha256Hex`: the same, but explicitly UTF-8 encoded. */
    private fun oldProposalSha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** The old `MemoryCanonicalizer.sha256Hex`: a hand-rolled nibble-to-hex builder. */
    private fun oldCanonicalizerSha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(((b.toInt() ushr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
    }

    /** The old 12-char variants: the first six raw digest bytes, and the first twelve hex chars. */
    private fun oldSixRawBytes(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(StandardCharsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }

    private fun oldTwelveHexChars(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(12)

    private val samples = listOf(
        "", "abc", "hello world", "purge:2026-01-01:3",
        "The meeting moved from Tuesday to Thursday at 3 pm.",
        "a".repeat(500), "éèê", "中文测试", "emoji 🚀 test",
    )

    @Test fun hex_matches_every_old_spelling() {
        for (s in samples) {
            assertEquals("ime.sha256 for $s", oldSha256Hex(s), Hashing.sha256Hex(s))
            assertEquals("ProposalIdentity.sha256Hex for $s", oldProposalSha256Hex(s), Hashing.sha256Hex(s))
            assertEquals("MemoryCanonicalizer.sha256Hex for $s", oldCanonicalizerSha256Hex(s.toByteArray(StandardCharsets.UTF_8)), Hashing.sha256Hex(s.toByteArray(StandardCharsets.UTF_8)))
            assertEquals("top level sha256 for $s", oldSha256Hex(s), sha256(s))
        }
    }

    @Test fun twelve_char_variants_match_both_old_spellings() {
        for (s in samples) {
            val sixRaw = oldSixRawBytes(s)
            val twelveHex = oldTwelveHexChars(s)
            // The two old spellings were different code but the same 12 characters.
            assertEquals("six raw bytes vs twelve hex chars for $s", sixRaw, twelveHex)
            assertEquals("sha256x12 for $s", twelveHex, Hashing.sha256x12(s))
        }
    }

    @Test fun known_digest_stays_the_same() {
        // The published SHA-256 of "abc".
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashing.sha256Hex("abc"))
        assertEquals("ba7816bf8f01", Hashing.sha256x12("abc"))
    }

    @Test fun hex_is_lower_case_and_the_right_width() {
        for (s in samples) {
            val hex = Hashing.sha256Hex(s)
            assertEquals("length of $s", 64, hex.length)
            assertEquals("lower case of $s", hex.lowercase(), hex)
            assertEquals("12 char width of $s", 12, Hashing.sha256x12(s).length)
        }
    }
}
