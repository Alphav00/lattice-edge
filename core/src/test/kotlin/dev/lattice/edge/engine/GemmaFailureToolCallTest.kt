package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GemmaFailureToolCallTest {
    private val raw = RuntimeException("LiteRT-LM: Status Code: 3. Message: Failed to parse tool calls from code block: call:remember{note:<|\"|>} error: Failed to parse FC tool calls")

    @Test fun parserErrorBecomesOnePlainLine() {
        assertEquals(GemmaFailure.TOOL_CALL, GemmaFailure.classify(raw, GemmaBackend.GPU))
        assertFalse(GemmaFailure.message(raw, GemmaBackend.GPU).contains("Status Code"))
    }
    @Test fun otherErrorsKeepTheirMessage() =
        assertEquals("boom", GemmaFailure.message(RuntimeException("boom"), null))
}
