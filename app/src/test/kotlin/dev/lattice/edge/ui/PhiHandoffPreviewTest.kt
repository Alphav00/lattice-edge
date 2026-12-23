package dev.lattice.edge.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhiHandoffPreviewTest {
    private fun score(status: ShadowStatus, cosine: Float? = null, detail: String? = null) =
        ShadowScore("C2", status, cosine, PhiShadowContract.DIM, 12L, 1L, detail)

    @Test
    fun payloadIsExactlyWhatTheDraftTurnSends() {
        val preview = phiHandoffPreview("C2", "Audit", "wait", "WAIT", "a <b> note", null)
        assertEquals("SYSTEM:\n${PhiTileDraftPrompt.SYSTEM}\n\nUSER:\n${PhiTileDraftPrompt.user("C2", "Audit", "wait", "WAIT", "a <b> note")}", preview.payload)
    }

    @Test
    fun noScoreSaysSo() {
        assertEquals("No shadow score for this tile.", phiHandoffPreview("C2", "Audit", "wait", "WAIT", "", null).shadow)
    }

    @Test
    fun noControllerSaysUnavailable() {
        assertEquals(
            "Draft controller unavailable. No shadow score for this tile.",
            phiHandoffPreview("C2", "Audit", "wait", "WAIT", "", null, controllerAvailable = false).shadow,
        )
    }

    @Test
    fun okScoreShowsCosineAndLatency() {
        val preview = phiHandoffPreview("C2", "Audit", "wait", "WAIT", "", score(ShadowStatus.OK, cosine = 0.8125f))
        assertEquals("Last shadow score: OK · cosine 0.813 · 256d · 12 ms", preview.shadow)
    }

    @Test
    fun failedScoreShowsStatusAndDetailWithoutACosine() {
        val preview = phiHandoffPreview("C2", "Audit", "wait", "WAIT", "", score(ShadowStatus.TIMEOUT, detail = "the pass ran out of time"))
        assertEquals("Last shadow score: TIMEOUT · the pass ran out of time · 256d · 12 ms", preview.shadow)
    }

    @Test
    fun redactsSensitiveTokensInPreviewPayloadAndShadowDetail() {
        val preview = phiHandoffPreview(
            tileId = "C2",
            title = "Card 4111 2222 3333 4444",
            sub = "wait",
            state = "WAIT",
            note = "ssn 123-45-6789\nverification code 123456\nkeep this line",
            score = score(ShadowStatus.ERROR, detail = "token 987654"),
        )
        assertFalse(preview.payload.contains("4111"))
        assertTrue(preview.payload.contains("123-45-6789") == false)
        assertFalse(preview.payload.contains("123456"))
        assertTrue(preview.payload.contains("[number]"))
        assertTrue(preview.payload.contains("[id]"))
        assertTrue(preview.payload.contains("[code]"))
        assertTrue(preview.payload.contains("\nkeep this line"))
        assertFalse(preview.shadow.contains("987654"))
        assertTrue(preview.shadow.contains("token [code]"))
    }
}
