package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class GgufMetadataTest {

    private fun u32(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun u64(value: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()

    private fun string(value: String): ByteArray {
        val bytes = value.toByteArray()
        return u64(bytes.size.toLong()) + bytes
    }

    private fun kv(key: String, type: Int, value: ByteArray): ByteArray =
        string(key) + u32(type) + value

    private fun gguf(version: Int, entries: List<ByteArray>, tensors: Long = 0L): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray())
        out.write(u32(version))
        out.write(u64(tensors))
        out.write(u64(entries.size.toLong()))
        entries.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** One tensor-info record: name, dims, ggml type, offset (#288). */
    private fun tensor(name: String, dims: List<Long>, type: Int = 0, offset: Long = 0L): ByteArray =
        string(name) + u32(dims.size) + dims.fold(ByteArray(0)) { acc, d -> acc + u64(d) } + u32(type) + u64(offset)

    /** Header, tensor table, padding to [align], then [dataBytes] bytes of tensor data. */
    private fun model(tensors: List<ByteArray>, dataBytes: Int, align: Int = 32, entries: List<ByteArray> = emptyList()): ByteArray {
        val head = gguf(3, entries, tensors = tensors.size.toLong()) + tensors.fold(ByteArray(0)) { acc, t -> acc + t }
        val pad = (align - head.size % align) % align
        return head + ByteArray(pad) + ByteArray(dataBytes)
    }

    private fun validate(bytes: ByteArray): String? {
        val f = File.createTempFile("gguf-structure-", ".gguf")
        return try {
            f.writeBytes(bytes)
            GgufMetadata.validateStructure(f)
        } finally {
            f.delete()
        }
    }

    private fun parse(bytes: ByteArray): Int? {
        val file = Files.createTempFile("gguf-metadata", ".gguf").toFile()
        return try {
            file.writeBytes(bytes)
            GgufMetadata.contextLength(file)
        } finally {
            file.delete()
        }
    }

    @Test fun reads_context_length_and_skips_a_token_array() {
        val tokens = kv(
            "tokenizer.ggml.tokens",
            9,
            u32(8) + u64(2) + string("a") + string("b"),
        )
        val bytes = gguf(
            3,
            listOf(
                kv("general.architecture", 8, string("llama")),
                tokens,
                kv("llama.context_length", 4, u32(4096)),
            ),
        )
        assertEquals(4096, parse(bytes))
    }

    @Test fun reads_a_uint64_context_length() {
        val bytes = gguf(3, listOf(kv("llama.context_length", 10, u64(2048))))
        assertEquals(2048, parse(bytes))
    }

    @Test fun returns_null_when_the_context_key_is_missing() {
        val bytes = gguf(3, listOf(kv("general.architecture", 8, string("llama"))))
        assertNull(parse(bytes))
    }

    @Test fun returns_null_for_gguf_v1() {
        assertNull(parse(gguf(1, emptyList())))
    }

    @Test fun returns_null_for_a_truncated_metadata_table() {
        val bytes = gguf(3, listOf(kv("llama.context_length", 4, u32(4096))))
        assertNull(parse(bytes.copyOf(bytes.size - 3)))
    }

    @Test fun returns_null_for_a_bad_magic() {
        val bytes = gguf(3, listOf(kv("llama.context_length", 4, u32(4096))))
        bytes[0] = 'X'.code.toByte()
        assertNull(parse(bytes))
    }

    @Test fun validateStructure_accepts_a_valid_tensor_table() {
        val bytes = model(
            listOf(tensor("a.weight", listOf(4, 2), offset = 0), tensor("b.weight", listOf(8), offset = 32)),
            dataBytes = 64,
            entries = listOf(kv("llama.context_length", 4, u32(4096))),
        )
        assertNull(validate(bytes))
    }

    @Test fun validateStructure_uses_general_alignment() {
        val bytes = model(
            listOf(tensor("a.weight", listOf(4), offset = 64)),
            dataBytes = 128,
            align = 64,
            entries = listOf(kv("general.alignment", 4, u32(64))),
        )
        assertNull(validate(bytes))
    }

    @Test fun validateStructure_rejects_zero_tensors() {
        assertNotNull(validate(gguf(3, emptyList(), tensors = 0L) + ByteArray(64)))
    }

    @Test fun validateStructure_rejects_a_tensor_offset_past_the_end() {
        assertNotNull(validate(model(listOf(tensor("a.weight", listOf(4), offset = 4096)), dataBytes = 64)))
    }

    @Test fun validateStructure_rejects_a_misaligned_offset() {
        assertNotNull(validate(model(listOf(tensor("a.weight", listOf(4), offset = 3)), dataBytes = 64)))
    }

    @Test fun validateStructure_rejects_bad_dimensions_and_types() {
        assertNotNull(validate(model(listOf(tensor("a.weight", emptyList())), dataBytes = 64)))
        assertNotNull(validate(model(listOf(tensor("a.weight", listOf(1, 1, 1, 1, 1))), dataBytes = 64)))
        assertNotNull(validate(model(listOf(tensor("a.weight", listOf(4), type = 9999)), dataBytes = 64)))
    }

    @Test fun validateStructure_rejects_impossible_counts_and_truncation() {
        // A forged 24-byte header with a huge tensor count.
        assertNotNull(validate(gguf(3, emptyList(), tensors = Long.MAX_VALUE) + ByteArray(64)))
        // A huge metadata count.
        val hugeKv = "GGUF".toByteArray() + u32(3) + u64(1) + u64(Long.MAX_VALUE) + ByteArray(64)
        assertNotNull(validate(hugeKv))
        // Tensor table cut short.
        val full = model(listOf(tensor("a.weight", listOf(4))), dataBytes = 64)
        assertNotNull(validate(full.copyOf(40)))
        // Header and table only, no tensor data.
        val head = gguf(3, emptyList(), tensors = 1L) + tensor("a.weight", listOf(4))
        assertNotNull(validate(head))
    }

    @Test fun validateStructure_rejects_version_1_and_big_endian() {
        assertNotNull(validate(gguf(1, emptyList(), tensors = 1L) + ByteArray(64)))
        val bigEndian = "GGUF".toByteArray() + byteArrayOf(0, 0, 0, 3) + ByteArray(80)
        assertNotNull(validate(bigEndian))
    }
}
