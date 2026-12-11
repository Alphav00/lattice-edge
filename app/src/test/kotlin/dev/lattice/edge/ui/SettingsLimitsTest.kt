package dev.lattice.edge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsLimitsTest {
    @Test fun limit_rows_without_gguf() {
        assertEquals(
            listOf(
                "Keyboard rewrite cap" to "4000 characters (message or selection)",
                "LiteRT-LM window" to "4096 tokens in + out",
                "Fallback wait" to "20 s",
            ),
            settingsLimitRows(fallbackWaitSeconds = 20, gguf = false),
        )
    }

    @Test fun limit_rows_with_gguf_add_the_reply_default() {
        assertEquals(
            listOf(
                "Keyboard rewrite cap" to "4000 characters (message or selection)",
                "LiteRT-LM window" to "4096 tokens in + out",
                "GGUF reply default" to "1024 tokens (Generation > Max tokens overrides)",
                "Fallback wait" to "45 s",
            ),
            settingsLimitRows(fallbackWaitSeconds = 45, gguf = true),
        )
    }
}
