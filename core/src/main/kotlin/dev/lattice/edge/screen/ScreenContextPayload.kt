package dev.lattice.edge.screen

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/**
 * Bounded, ephemeral screen-context payload (`v1.0`) for `CHI-85` (`SYNAPSE`).
 *
 * Enforces:
 * - [ephemeral] == true (never persisted to Room or disk)
 * - UTF-8 size of [redactedText] <= [MAX_TEXT_BYTES] (32 KiB)
 * - Deterministic [sha256_12] digest computed over the canonical UTF-8 payload fields, and
 *   verified on every construction (including `copy` and deserialization)
 * - [packageName] contains no `|`, so the `|`-joined canonical digest string has one parse
 *
 * With `encodeDefaults = false` the default-valued [sha256_12] is not serialized, so a decoded
 * payload carries a freshly computed digest and proves nothing about what the user approved.
 */
@Serializable
data class ScreenContextPayload(
    val schemaVersion: String = SCHEMA_VERSION,
    val packageName: String,
    val redactedText: String,
    val nodeCount: Int,
    val capturedAtEpochMs: Long,
    val ephemeral: Boolean = true,
    val sha256_12: String = computeSha256_12(
        schemaVersion = schemaVersion,
        packageName = packageName,
        redactedText = redactedText,
        nodeCount = nodeCount,
        capturedAtEpochMs = capturedAtEpochMs,
    ),
) {
    init {
        require(schemaVersion == SCHEMA_VERSION) { "Unsupported schemaVersion: $schemaVersion" }
        require(ephemeral) { "ScreenContextPayload must remain ephemeral" }
        require(nodeCount >= 0) { "nodeCount must be non-negative" }
        // Only redactedText (last in the canonical string) may hold the separator; Android package
        // names cannot contain it, and the other fields are fixed or numeric.
        require('|' !in packageName) { "packageName must not contain '|'" }
        val textBytes = redactedText.toByteArray(Charsets.UTF_8).size
        require(textBytes <= MAX_TEXT_BYTES) {
            "redactedText exceeds 32 KiB cap ($textBytes > $MAX_TEXT_BYTES)"
        }
        require(sha256_12.length == 12 && sha256_12.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Invalid sha256_12 digest format"
        }
        // The digest is what the user approves; it must always match the content it describes,
        // so copy(), direct construction or deserialization cannot swap text under an old digest.
        require(
            sha256_12 == computeSha256_12(
                schemaVersion = schemaVersion,
                packageName = packageName,
                redactedText = redactedText,
                nodeCount = nodeCount,
                capturedAtEpochMs = capturedAtEpochMs,
            ),
        ) { "sha256_12 does not match payload content" }
    }

    fun utf8ByteSize(): Int = redactedText.toByteArray(Charsets.UTF_8).size

    companion object {
        const val SCHEMA_VERSION = "1.0"
        const val MAX_TEXT_BYTES = 32 * 1024

        /**
         * Creates a bounded [ScreenContextPayload], truncating [redactedText] cleanly at a UTF-8
         * boundary if it exceeds [MAX_TEXT_BYTES].
         */
        fun bounded(
            packageName: String,
            redactedText: String,
            nodeCount: Int,
            capturedAtEpochMs: Long,
        ): ScreenContextPayload {
            val boundedText = truncateUtf8(redactedText, MAX_TEXT_BYTES)
            return ScreenContextPayload(
                packageName = packageName,
                redactedText = boundedText,
                nodeCount = nodeCount,
                capturedAtEpochMs = capturedAtEpochMs,
            )
        }

        fun computeSha256_12(
            schemaVersion: String,
            packageName: String,
            redactedText: String,
            nodeCount: Int,
            capturedAtEpochMs: Long,
        ): String {
            val canonical = "$schemaVersion|$packageName|$nodeCount|$capturedAtEpochMs|$redactedText"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8))
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }

        internal fun truncateUtf8(input: String, maxBytes: Int): String {
            val bytes = input.toByteArray(Charsets.UTF_8)
            if (bytes.size <= maxBytes) return input
            var end = maxBytes
            while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
                end--
            }
            return String(bytes, 0, end, Charsets.UTF_8)
        }
    }
}

/**
 * 1-slot conflated in-memory buffer for [ScreenContextPayload].
 *
 * New captures overwrite any unconsumed slot immediately; [take] atomically consumes and clears
 * the slot so screen context is never retained across turns or persisted.
 */
class ScreenContextBuffer {
    private val slot = AtomicReference<ScreenContextPayload?>(null)

    fun put(payload: ScreenContextPayload) {
        slot.set(payload)
    }

    fun peek(): ScreenContextPayload? = slot.get()

    fun take(): ScreenContextPayload? = slot.getAndSet(null)

    fun clear() {
        slot.set(null)
    }
}
