package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GemmaFailureTest {
    private fun kind(message: String, backend: GemmaBackend? = GemmaBackend.NPU) =
        GemmaFailure.classify(RuntimeException(message), backend)

    @Test fun firmware_wins_over_the_generic_npu_branch() {
        // Both "edgetpu" (firmware) and "npu"/"plugin" (generic NPU) are in the text: firmware wins.
        val t = RuntimeException("NPU plugin: Unsupported directive edgetpu_performance_mode")
        assertEquals(GemmaFailure.FIRMWARE, GemmaFailure.classify(t, GemmaBackend.NPU))
        assertEquals(GemmaNpu.FIRMWARE_MESSAGE, GemmaFailure.message(t, GemmaBackend.NPU))
        assertEquals("NPU plugin or driver is unavailable on this device", GemmaFailure.message(RuntimeException("NPU plugin not found"), GemmaBackend.NPU))
    }

    @Test fun memory_wins_over_npu_and_firmware() {
        assertEquals(GemmaFailure.MEMORY, kind("npu: out of memory while loading edgetpu cache"))
        assertEquals(GemmaFailure.MEMORY, GemmaFailure.classify(OutOfMemoryError("boom"), GemmaBackend.NPU))
        assertEquals("Not enough memory to load model", GemmaFailure.message(OutOfMemoryError(), GemmaBackend.NPU))
    }

    @Test fun causes_are_read_too() {
        val t = IllegalStateException("init failed", RuntimeException("DISPATCH_OP failed"))
        assertEquals(GemmaFailure.FIRMWARE, GemmaFailure.classify(t, GemmaBackend.NPU))
    }

    @Test fun npu_link_errors_and_unsupported() {
        assertEquals(GemmaFailure.NPU, GemmaFailure.classify(UnsatisfiedLinkError("libfoo.so"), GemmaBackend.NPU))
        assertEquals(GemmaFailure.NATIVE_LIBRARY, GemmaFailure.classify(UnsatisfiedLinkError("libfoo.so"), null))
        assertEquals(GemmaFailure.UNSUPPORTED, kind("Op not supported by accelerator"))
        assertEquals(GemmaFailure.OTHER, kind("Op not supported by accelerator", GemmaBackend.GPU))
        // The unsupported case keeps the error's own text.
        assertEquals("Op not supported by accelerator", GemmaFailure.message(RuntimeException("Op not supported by accelerator"), GemmaBackend.NPU))
    }

    @Test fun only_lasting_npu_failures_are_remembered() {
        assertTrue(GemmaFailure.FIRMWARE.rememberForNpu)
        assertTrue(GemmaFailure.NPU.rememberForNpu)
        assertTrue(GemmaFailure.NATIVE_LIBRARY.rememberForNpu)
        assertTrue(GemmaFailure.UNSUPPORTED.rememberForNpu)
        assertFalse(GemmaFailure.MEMORY.rememberForNpu)
        assertFalse(GemmaFailure.OTHER.rememberForNpu)
        assertFalse(GemmaFailure.GPU.rememberForNpu)
        assertFalse(GemmaFailure.MODEL_FILE.rememberForNpu)
        assertFalse(GemmaFailure.NOT_FOUND.rememberForNpu)
        assertFalse(kind("Not enough memory: bad_alloc").rememberForNpu)
        assertFalse(kind("timed out waiting for service").rememberForNpu)
    }

    @Test fun llm_metadata_not_found_maps_to_model_file() {
        val t = RuntimeException("LlmMetadata not found in .litertlm bundle")
        assertEquals(GemmaFailure.MODEL_FILE, GemmaFailure.classify(t, GemmaBackend.GPU))
        assertFalse(GemmaFailure.classify(t, GemmaBackend.NPU).rememberForNpu)
        assertEquals(
            "Model file is corrupt or unsupported; re-download or import a valid .litertlm file",
            GemmaFailure.message(t, GemmaBackend.GPU),
        )
    }

    @Test fun other_errors_keep_their_message() {
        assertEquals("timed out", GemmaFailure.message(RuntimeException("timed out"), GemmaBackend.NPU))
        assertEquals("RuntimeException", GemmaFailure.message(RuntimeException(), null))
        assertEquals("Model file not found", GemmaFailure.message(RuntimeException("ENOENT: x"), null))
    }
}
