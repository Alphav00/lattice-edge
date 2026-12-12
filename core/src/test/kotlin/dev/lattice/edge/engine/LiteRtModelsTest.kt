package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LiteRtModelsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun modelsDir(): File = tmp.newFolder("models")

    @Test fun configured_path_wins_when_the_file_exists() {
        val dir = modelsDir()
        File(dir, LiteRtModels.LEGACY_NAME).writeText("legacy")
        val qwen = File(dir, "qwen3-0.6b.litertlm").apply { writeText("qwen") }
        assertEquals(qwen, LiteRtModels.resolve(qwen.absolutePath, dir))
    }

    @Test fun missing_configured_file_falls_back_to_legacy() {
        val dir = modelsDir()
        val legacy = File(dir, LiteRtModels.LEGACY_NAME).apply { writeText("legacy") }
        assertEquals(legacy, LiteRtModels.resolve(File(dir, "gone.litertlm").absolutePath, dir))
        assertEquals(legacy, LiteRtModels.resolve("", dir))
        assertEquals(legacy, LiteRtModels.resolve("   ", dir))
    }

    @Test fun nothing_on_disk_resolves_to_none() {
        val dir = modelsDir()
        assertNull(LiteRtModels.resolve("", dir))
        assertNull(LiteRtModels.resolve(File(dir, "gone.litertlm").absolutePath, dir))
        assertEquals(File(dir, LiteRtModels.LEGACY_NAME), LiteRtModels.resolveOrLegacy("", dir))
    }

    @Test fun a_directory_is_not_a_model() {
        val dir = modelsDir()
        val sub = File(dir, "x.litertlm").apply { mkdirs() }
        assertNull(LiteRtModels.resolve(sub.absolutePath, dir))
    }

    @Test fun tools_only_for_gemma_files() {
        assertTrue(LiteRtModels.supportsTools("gemma.litertlm"))
        assertTrue(LiteRtModels.supportsTools("Gemma-4-E2B-it.litertlm"))
        assertFalse(LiteRtModels.supportsTools("qwen3-0.6b.litertlm"))
        assertFalse(LiteRtModels.supportsTools("my-gemma.litertlm"))
        assertFalse(LiteRtModels.supportsTools(null))
    }

    @Test fun names_are_sanitized_and_must_end_with_litertlm() {
        assertEquals("gemma-4-E2B-it.litertlm", LiteRtModels.sanitizeName("gemma-4-E2B-it.litertlm"))
        assertEquals("My_model__1_.litertlm", LiteRtModels.sanitizeName("My model (1).litertlm"))
        assertEquals("evil.litertlm", LiteRtModels.sanitizeName("../../evil.litertlm"))
        assertEquals("hidden.litertlm", LiteRtModels.sanitizeName("..hidden.litertlm"))
        assertEquals("X.litertlm", LiteRtModels.sanitizeName("X.LITERTLM"))
        assertNull(LiteRtModels.sanitizeName("model.gguf"))
        assertNull(LiteRtModels.sanitizeName(".litertlm"))
        assertNull(LiteRtModels.sanitizeName(""))
        assertNull(LiteRtModels.sanitizeName(null))
    }

    @Test fun name_from_url_uses_the_last_path_segment() {
        assertEquals(
            "gemma-4-E2B-it.litertlm",
            LiteRtModels.nameFromUrl("https://huggingface.co/litert-community/gemma-4-E2B-it/resolve/main/gemma-4-E2B-it.litertlm?download=true"),
        )
        assertEquals("Qwen3_0.6B.litertlm", LiteRtModels.nameFromUrl("https://example.com/m/Qwen3%200.6B.litertlm#x"))
        assertNull(LiteRtModels.nameFromUrl("https://example.com/download?id=42"))
    }

    @Test fun list_returns_only_litertlm_files_sorted() {
        val dir = modelsDir()
        File(dir, "b.litertlm").writeText("b")
        File(dir, "A.litertlm").writeText("a")
        File(dir, "c.litertlm.part").writeText("p")
        File(dir, "model.gguf").writeText("g")
        assertEquals(listOf("A.litertlm", "b.litertlm"), LiteRtModels.list(dir).map { it.name })
        assertTrue(LiteRtModels.list(File(dir, "missing")).isEmpty())
    }

    @Test fun list_leaves_out_embeddinggemma_bundles_so_they_never_become_the_chat_model() {
        val dir = modelsDir()
        File(dir, "gemma.litertlm").writeText("g")
        File(dir, "embeddinggemma-2-740m (1).litertlm").writeText("e")
        File(dir, "embeddinggemma-2-text-270m.litertlm").writeText("e")
        File(dir, "embeddinggemma-2-740m_Google_Tensor_G5.litertlm").writeText("e")
        assertEquals(listOf("gemma.litertlm"), LiteRtModels.list(dir).map { it.name })
    }

    @Test fun list_leaves_out_voice_bundles_so_they_never_become_the_chat_model() {
        val dir = modelsDir()
        File(dir, "lfm2.5.litertlm").writeText("l")
        File(dir, "kokoro_int8_gpu_fp16.litertlm").writeText("k")
        File(dir, "Phonon_INT8.litertlm").writeText("p")
        assertEquals(listOf("lfm2.5.litertlm"), LiteRtModels.list(dir).map { it.name })
    }

    @Test fun a_saved_voice_or_decision_bundle_path_is_not_used_as_the_chat_model() {
        val dir = modelsDir()
        val kokoro = File(dir, "kokoro_int8_gpu_fp16.litertlm").apply { writeText("k") }
        val decision = File(dir, "embeddinggemma-2-740m.litertlm").apply { writeText("e") }
        assertNull(LiteRtModels.resolve(kokoro.absolutePath, dir))
        assertNull(LiteRtModels.resolve(decision.absolutePath, dir))
        val legacy = File(dir, LiteRtModels.LEGACY_NAME).apply { writeText("legacy") }
        assertEquals(legacy, LiteRtModels.resolve(kokoro.absolutePath, dir))
        assertTrue(LiteRtModels.isNonChatBundle(kokoro))
        assertFalse(LiteRtModels.isNonChatBundle(legacy))
    }

    @Test fun copies_of_voice_bundles_are_recognised_but_other_models_are_not() {
        assertTrue(LiteRtModels.isVoiceBundleName("kokoro_int8_gpu_fp16 (1).litertlm"))
        assertTrue(LiteRtModels.isVoiceBundleName("Kokoro-INT8-GPU-FP16.litertlm"))
        assertTrue(LiteRtModels.isVoiceBundleName("phonon_int8_copy.litertlm"))
        assertFalse(LiteRtModels.isVoiceBundleName("gemma-4-e2b.litertlm"))
        assertFalse(LiteRtModels.isVoiceBundleName("kokoro.litertlm"))
        assertFalse(LiteRtModels.isVoiceBundleName(""))
    }
}
