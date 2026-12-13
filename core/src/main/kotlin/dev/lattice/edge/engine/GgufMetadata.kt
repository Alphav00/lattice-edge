package dev.lattice.edge.engine

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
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
    private const val MAX_TENSORS = 200_000L
    private const val MAX_DIMS = 4
    /** ggml type ids are small; anything past this is corrupt. */
    private const val MAX_GGML_TYPE = 256
    private const val DEFAULT_ALIGNMENT = 32L
    private const val ALIGNMENT_KEY = "general.alignment"
    private const val TYPE_UINT32 = 4

    /**
     * Structural GGUF validation (#288), run on import before the file is moved into place and
     * before native code ever parses it. Checks magic, version 2 or 3 (little-endian), a non-zero
     * and bounded tensor count, a bounded metadata table, and the tensor-info table: every tensor has
     * 1 to 4 dimensions, a known-range type, an offset aligned to `general.alignment`, and starts
     * inside the file. Tensor byte sizes are not checked (that needs the ggml type table).
     * Returns null when valid, or a user-facing error message.
     */
    fun validateStructure(file: File): String? {
        if (!file.isFile || !file.canRead()) return "GGUF model file is not readable"
        val fileLength = file.length()
        return try {
            CountingInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { input ->
                val reader = Reader(input)
                if (reader.readAscii(4) != MAGIC) return "Invalid .gguf file header (expected GGUF magic bytes)"
                val version = reader.readU32()
                if (version != 2 && version != 3) return "Unsupported GGUF version: $version"
                val tensorCount = reader.readU64()
                if (tensorCount <= 0L) return "GGUF file contains no tensors"
                if (tensorCount > MAX_TENSORS) return "GGUF tensor count out of bounds"
                val kvCount = reader.readU64()
                if (kvCount < 0L || kvCount > MAX_METADATA_ENTRIES) return "GGUF metadata entry count out of bounds"
                var alignment = DEFAULT_ALIGNMENT
                var i = 0L
                while (i < kvCount) {
                    val key = reader.readKey()
                    val type = reader.readU32()
                    if (key == ALIGNMENT_KEY) {
                        if (type != TYPE_UINT32) return "GGUF general.alignment has the wrong type"
                        alignment = reader.readU32().toLong() and 0xFFFF_FFFFL
                        if (alignment <= 0L || alignment and (alignment - 1) != 0L) return "GGUF alignment is not a power of two"
                    } else {
                        reader.skipValue(type, 0)
                    }
                    i++
                }
                val offsets = LongArray(tensorCount.toInt())
                var t = 0
                while (t < offsets.size) {
                    reader.readKey()
                    val dims = reader.readU32()
                    if (dims !in 1..MAX_DIMS) return "GGUF tensor has $dims dimensions"
                    repeat(dims) {
                        if (reader.readU64() < 0L) return "GGUF tensor dimension out of bounds"
                    }
                    val ggmlType = reader.readU32()
                    if (ggmlType !in 0 until MAX_GGML_TYPE) return "GGUF tensor type $ggmlType is out of range"
                    val offset = reader.readU64()
                    if (offset < 0L || offset % alignment != 0L) return "GGUF tensor offset is not aligned"
                    offsets[t] = offset
                    t++
                }
                val headerEnd = input.count
                val dataStart = (headerEnd + alignment - 1) / alignment * alignment
                if (dataStart >= fileLength) return "GGUF file is truncated before tensor data"
                val room = fileLength - dataStart
                if (offsets.any { it >= room }) return "GGUF tensor data starts past the end of the file"
                null
            }
        } catch (e: EOFException) {
            "GGUF metadata is truncated"
        } catch (e: Exception) {
            "Malformed GGUF structure: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Counts bytes consumed so the tensor data start can be computed. */
    private class CountingInputStream(inner: InputStream) : FilterInputStream(inner) {
        var count = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count += it }

        override fun skip(n: Long): Long = super.skip(n).also { if (it > 0) count += it }

        override fun markSupported(): Boolean = false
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
