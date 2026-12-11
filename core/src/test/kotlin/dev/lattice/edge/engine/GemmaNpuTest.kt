package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GemmaNpuTest {
    @Test fun sampler_is_skipped_only_on_npu() {
        assertFalse(GemmaNpu.samplerAllowed(GemmaBackend.NPU))
        assertTrue(GemmaNpu.samplerAllowed(GemmaBackend.GPU))
        // The CPU safety fallback keeps the chat's sampling settings.
        assertTrue(GemmaNpu.samplerAllowed(null))
    }

    @Test fun firmware_mismatch_patterns_any_case() {
        assertTrue(GemmaNpu.isFirmwareMismatch("Unsupported directive: edgetpu_performance_mode"))
        assertTrue(GemmaNpu.isFirmwareMismatch("INTERNAL: DISPATCH_OP failed to prepare"))
        assertTrue(GemmaNpu.isFirmwareMismatch("RuntimeException | EdgeTPU delegate error"))
        assertTrue(GemmaNpu.isFirmwareMismatch("UNSUPPORTED DIRECTIVE"))
        assertFalse(GemmaNpu.isFirmwareMismatch("NPU plugin not found"))
        assertFalse(GemmaNpu.isFirmwareMismatch("dispatch failed"))
        assertFalse(GemmaNpu.isFirmwareMismatch(""))
        assertFalse(GemmaNpu.isFirmwareMismatch(null))
    }

    @Test fun failure_key_changes_with_file_size_or_build() {
        val k = GemmaNpu.failureKey("gemma-npu.litertlm", 3_000_000_000L, "google/frankel/frankel:16/BP2A/1:user/release-keys")
        assertEquals(k, GemmaNpu.failureKey(" gemma-npu.litertlm ", 3_000_000_000L, "google/frankel/frankel:16/BP2A/1:user/release-keys "))
        assertNotEquals(k, GemmaNpu.failureKey("other.litertlm", 3_000_000_000L, "google/frankel/frankel:16/BP2A/1:user/release-keys"))
        assertNotEquals(k, GemmaNpu.failureKey("gemma-npu.litertlm", 3_000_000_001L, "google/frankel/frankel:16/BP2A/1:user/release-keys"))
        assertNotEquals(k, GemmaNpu.failureKey("gemma-npu.litertlm", 3_000_000_000L, "google/frankel/frankel:16/BP3A/2:user/release-keys"))
    }

    @Test fun npu_is_skipped_only_for_the_same_key() {
        val k = GemmaNpu.failureKey("m.litertlm", 10L, "fp")
        assertTrue(GemmaNpu.skipNpu(GemmaBackend.NPU, k, k))
        assertFalse(GemmaNpu.skipNpu(GemmaBackend.GPU, k, k))
        assertFalse(GemmaNpu.skipNpu(GemmaBackend.NPU, null, k))
        assertFalse(GemmaNpu.skipNpu(GemmaBackend.NPU, "", k))
        // A new OS build or another file tries NPU again.
        assertFalse(GemmaNpu.skipNpu(GemmaBackend.NPU, GemmaNpu.failureKey("m.litertlm", 10L, "fp2"), k))
    }

    @Test fun ready_states() {
        assertEquals("Ready on GPU", GemmaNpu.readyState(GemmaBackend.GPU, GemmaBackend.GPU, null, null))
        assertEquals("Ready on NPU (sampling settings not applied)", GemmaNpu.readyState(GemmaBackend.NPU, GemmaBackend.NPU, null, null))
        assertEquals(
            "Ready on GPU (NPU skipped: it failed before on this model and system build)",
            GemmaNpu.readyState(GemmaBackend.NPU, GemmaBackend.GPU, null, GemmaNpu.SKIPPED_NOTE),
        )
        assertEquals("Ready on CPU (fallback from NPU: boom)", GemmaNpu.readyState(GemmaBackend.NPU, null, "boom", null))
    }

    @Test fun ready_states_with_speculative_decoding() {
        assertEquals("Ready on GPU + MTP", GemmaNpu.readyState(GemmaBackend.GPU, GemmaBackend.GPU, null, null, speculative = true))
        assertEquals(
            "Ready on GPU + MTP (NPU skipped: it failed before on this model and system build)",
            GemmaNpu.readyState(GemmaBackend.NPU, GemmaBackend.GPU, null, GemmaNpu.SKIPPED_NOTE, speculative = true),
        )
        assertEquals(
            "Ready on NPU (sampling settings not applied)",
            GemmaNpu.readyState(GemmaBackend.NPU, GemmaBackend.NPU, null, null, speculative = true),
        )
        assertEquals(
            "Ready on CPU (fallback from GPU: boom)",
            GemmaNpu.readyState(GemmaBackend.GPU, null, "boom", null, speculative = true),
        )
    }
}
