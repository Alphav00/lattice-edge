package dev.lattice.edge.engine

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Reads the model's trained context length from the GGUF metadata table (#285), without loading
 * the model. The value is the `{arch}.context_length` key from GGUF v2 and v3 files.
 *
 * Returns null for GGUF v1, big-endian, malformed or truncated files, and for files without a
 * context key. The caller then uses the conservative GgufEngine.UNKNOWN_CONTEXT_TOKENS window.
 */
object GgufMetadata {
    private const val MAGIC = "GGUF"
    private const val MAX_KEY_BYTES = 65_535L
    private const val MAX_STRING_BYTES = 64L * 1024 * 1024
    private const val MAX_METADATA_ENTRIES = 1_000_000L
    private const val MAX_ARRAY_ELEMENTS = 5_000_000L
    private const val MAX_ARRAY_DEPTH = 8

    /**
     * Structural GGUF validation (#288): verifies magic, version, non-zero tensor count, bounded KV
     * metadata table (no truncated keys, strings, or arrays), and trailing payload bytes after the
     * metadata header. Returns null when valid, or a user-facing error message.
     */
    fun validateStructure(file: File): String? {
        if (!file.isFile || !file.canRead()) return "GGUF model file is not readable"
        return try {
            BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
                val reader = Reader(input)
                if (reader.readAscii(4) != MAGIC) return "Invalid .gguf file header (expected GGUF magic bytes)"
                val version = reader.readU32()
                if (version != 2 && version != 3) return "Unsupported GGUF version: $version"
                val tensorCount = reader.readU64()
                if (tensorCount <= 0L) return "GGUF file contains no tensors"
                val kvCount = reader.readU64()
                if (kvCount < 0L || kvCount > MAX_METADATA_ENTRIES) return "GGUF metadata entry count out of bounds"
                var i = 0L
                while (i < kvCount) {
                    reader.readKey()
                    val type = reader.readU32()
                    reader.skipValue(type, 0)
                    i++
                }
                if (input.read() < 0) return "GGUF file is truncated before tensor descriptors"
                null
            }
        } catch (e: EOFException) {
            "GGUF metadata is truncated"
        } catch (e: Exception) {
            "Malformed GGUF structure: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** The trained context length, or null when it cannot be read safely. */
    fun contextLength(file: File): Int? {
        if (!file.isFile || !file.canRead()) return null
        return try {
            BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
                read(input)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun read(input: InputStream): Int? {
        val reader = Reader(input)
        if (reader.readAscii(4) != MAGIC) return null
        val version = reader.readU32()
        // GGUF v1 uses 32-bit header counts and string lengths. The caller uses the safe fallback.
        if (version != 2 && version != 3) return null
        reader.readU64() // tensor count
        val kvCount = reader.readU64()
        if (kvCount < 0 || kvCount > MAX_METADATA_ENTRIES) return null
        var i = 0L
        while (i < kvCount) {
            val key = reader.readKey()
            val type = reader.readU32()
            if (key.endsWith(".context_length")) {
                reader.readContextValue(type)?.let { return it }
            } else {
                reader.skipValue(type, 0)
            }
            i++
        }
        return null
    }

    private class Reader(private val input: InputStream) {
        fun readAscii(n: Int): String {
            val bytes = ByteArray(n)
            readFully(bytes)
            return String(bytes, Charsets.US_ASCII)
        }

        fun readKey(): String {
            val length = readU64()
            if (length !in 1..MAX_KEY_BYTES) throw IllegalArgumentException("bad GGUF key length")
            val bytes = ByteArray(length.toInt())
            readFully(bytes)
            return String(bytes, Charsets.US_ASCII)
        }

        fun readU32(): Int = readLE(4).toInt()

        fun readU64(): Long = readLE(8)

        fun readContextValue(type: Int): Int? {
            val value = when (type) {
                0, 1 -> readLE(1)
                2, 3 -> readLE(2)
                4, 5 -> readLE(4)
                10, 11 -> readLE(8)
                else -> {
                    skipValue(type, 0)
                    return null
                }
            }
            return value.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
        }

        fun skipValue(type: Int, depth: Int) {
            when (type) {
                0, 1, 7 -> skipFully(1)
                2, 3 -> skipFully(2)
                4, 5, 6 -> skipFully(4)
                10, 11, 12 -> skipFully(8)
                8 -> skipString()
                9 -> {
                    val elementType = readU32()
                    val count = readU64()
                    skipArray(elementType, count, depth + 1)
                }
                else -> throw IllegalArgumentException("bad GGUF value type $type")
            }
        }

        private fun skipArray(elementType: Int, count: Long, depth: Int) {
            if (count < 0 || count > MAX_ARRAY_ELEMENTS) throw IllegalArgumentException("bad GGUF array")
            if (depth > MAX_ARRAY_DEPTH) throw IllegalArgumentException("GGUF arrays too deep")
            when (elementType) {
                0, 1, 7 -> skipElements(count, 1)
                2, 3 -> skipElements(count, 2)
                4, 5, 6 -> skipElements(count, 4)
                10, 11, 12 -> skipElements(count, 8)
                8 -> {
                    var i = 0L
                    while (i < count) {
                        skipString()
                        i++
                    }
                }
                9 -> {
                    var i = 0L
                    while (i < count) {
                        val nestedType = readU32()
                        val nestedCount = readU64()
                        skipArray(nestedType, nestedCount, depth + 1)
                        i++
                    }
                }
                else -> throw IllegalArgumentException("bad GGUF array type $elementType")
            }
        }

        private fun skipElements(count: Long, size: Int) {
            if (count > Long.MAX_VALUE / size) throw IllegalArgumentException("GGUF array too large")
            skipFully(count * size)
        }

        private fun skipString() {
            val length = readU64()
            if (length < 0 || length > MAX_STRING_BYTES) throw IllegalArgumentException("bad GGUF string")
            skipFully(length)
        }

        private fun readLE(bytes: Int): Long {
            var value = 0L
            for (i in 0 until bytes) {
                val b = input.read()
                if (b < 0) throw EOFException("truncated GGUF")
                value = value or (b.toLong() shl (8 * i))
            }
            return value
        }

        private fun readFully(bytes: ByteArray) {
            var offset = 0
            while (offset < bytes.size) {
                val n = input.read(bytes, offset, bytes.size - offset)
                if (n < 0) throw EOFException("truncated GGUF")
                offset += n
            }
        }

        private fun skipFully(count: Long) {
            var remaining = count
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped > 0) {
                    remaining -= skipped
                } else {
                    if (input.read() < 0) throw EOFException("truncated GGUF")
                    remaining--
                }
            }
        }
    }
}
