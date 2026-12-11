package dev.lattice.edge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsLimitsTest {
    @Test fun limit_rows_without_gguf() {
        assertEquals(
            listOf(
                "Keyboard rewrite cap" to "8000 characters (message or selection)",
                "LiteRT-LM window" to "8192 tokens in + out",
                "Open WebUI minimum" to "32000 tokens context",
                "Open WebUI max tokens" to "32768 (Generation > Max tokens)",
                "Fallback wait" to "20 s",
            ),
            settingsLimitRows(fallbackWaitSeconds = 20, gguf = false),
        )
    }

    @Test fun limit_rows_with_gguf_add_the_reply_default() {
        assertEquals(
            listOf(
                "Keyboard rewrite cap" to "8000 characters (message or selection)",
                "LiteRT-LM window" to "8192 tokens in + out",
                "GGUF reply default" to "4096 tokens (Generation > Max tokens overrides)",
                "Open WebUI minimum" to "32000 tokens context",
                "Open WebUI max tokens" to "32768 (Generation > Max tokens)",
                "Fallback wait" to "45 s",
            ),
            settingsLimitRows(fallbackWaitSeconds = 45, gguf = true),
        )
    }
}
