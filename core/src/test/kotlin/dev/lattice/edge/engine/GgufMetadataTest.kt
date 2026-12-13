package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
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
        out.write(u64(0))
        out.write(u64(entries.size.toLong()))
        entries.forEach { out.write(it) }
        return out.toByteArray()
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

    @Test fun validateStructure_accepts_valid_gguf_with_tensor_payload() {
        val f = File.createTempFile("gguf-valid-", ".gguf")
        try {
            val header = gguf(3, listOf(kv("llama.context_length", 4, u32(4096))), tensors = 1L)
            f.writeBytes(header + byteArrayOf(1, 2, 3, 4))
            assertNull(GgufMetadata.validateStructure(f))
        } finally {
            f.delete()
        }
    }

    @Test fun validateStructure_rejects_zero_tensors_or_truncated_payload() {
        val f = File.createTempFile("gguf-invalid-", ".gguf")
        try {
            f.writeBytes(gguf(3, listOf(kv("llama.context_length", 4, u32(4096))), tensors = 0L) + byteArrayOf(1))
            assertNotNull(GgufMetadata.validateStructure(f))

            f.writeBytes(gguf(3, listOf(kv("llama.context_length", 4, u32(4096))), tensors = 1L))
            assertNotNull(GgufMetadata.validateStructure(f))
        } finally {
            f.delete()
        }
    }
}
