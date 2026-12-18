package dev.lattice.edge.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsLimitsTest {
    @Test fun limit_rows_without_gguf() {
        assertEquals(
            listOf(
                "Keyboard rewrite cap" to "8000 characters (message or selection)",
                "LiteRT-LM window" to "8192 tokens in + out (4096 if the larger one fails to load)",
                "Max tokens setting" to "up to 32768; a reply also has to fit the model's window, on-device at most 4096",
                "Fallback wait" to "20 s",
            ),
            settingsLimitRows(fallbackWaitSeconds = 20, gguf = false),
        )
    }

    @Test fun limit_rows_with_gguf_add_the_reply_default() {
        assertEquals(
            listOf(
                "Keyboard rewrite cap" to "8000 characters (message or selection)",
                "LiteRT-LM window" to "8192 tokens in + out (4096 if the larger one fails to load)",
                "GGUF reply default" to "4096 tokens (Generation > Max tokens overrides)",
                "Max tokens setting" to "up to 32768; a reply also has to fit the model's window, on-device at most 4096",
                "Fallback wait" to "45 s",
            ),
            settingsLimitRows(fallbackWaitSeconds = 45, gguf = true),
        )
    }

    @Test fun max_tokens_note_only_above_the_local_cap() {
        assertEquals(null, localMaxTokensNote(null))
        assertEquals(null, localMaxTokensNote(4096))
        assertEquals(
            "On-device engines use at most 4096 of these (half their window), so the rest is left for the prompt.",
            localMaxTokensNote(32768),
        )
    }
}
