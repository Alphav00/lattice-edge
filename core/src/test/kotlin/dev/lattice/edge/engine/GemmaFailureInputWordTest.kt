package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * "npu" is a substring of "input": an error that only mentions an input (LiteRT-LM's context
 * overflow, a bad input tensor) must not read as an NPU plugin/driver failure.
 */
class GemmaFailureInputWordTest {
    private val overflow = "Input token ids are too long. Exceeding the maximum number of tokens allowed: 4200 >= 4096"

    @Test fun context_overflow_on_gpu_keeps_its_own_message() {
        val t = RuntimeException(overflow)
        assertEquals(GemmaFailure.OTHER, GemmaFailure.classify(t, GemmaBackend.GPU))
        assertEquals(overflow, GemmaFailure.message(t, GemmaBackend.GPU))
    }

    @Test fun context_overflow_on_cpu_is_not_an_npu_failure() {
        assertEquals(GemmaFailure.OTHER, GemmaFailure.classify(RuntimeException(overflow), null))
    }

    @Test fun input_error_on_npu_is_not_remembered_as_a_lasting_npu_failure() {
        // An input-shape error at NPU init is not a missing plugin/driver; remembering it skips NPU for good.
        val kind = GemmaFailure.classify(RuntimeException("Failed to create session: bad input shape [1, 4096]"), GemmaBackend.NPU)
        assertFalse("classified as $kind", kind.rememberForNpu)
    }

    @Test fun npu_as_its_own_word_still_reads_as_npu() {
        assertEquals(GemmaFailure.NPU, GemmaFailure.classify(RuntimeException("NPU_DELEGATE init failed"), null))
        assertEquals(GemmaFailure.NPU, GemmaFailure.classify(RuntimeException("npu delegate missing"), null))
        assertEquals(GemmaFailure.NPU, GemmaFailure.classify(RuntimeException("load gemma-npu.litertlm: npu: init failed"), null))
    }
}
