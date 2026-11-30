package dev.lattice.edge.ime

import dev.lattice.edge.ime.Sensitivity.NORMAL
import dev.lattice.edge.ime.Sensitivity.SENSITIVE
import dev.lattice.edge.ime.SensitivityGate as G
import org.junit.Assert.assertEquals
import org.junit.Test

class SensitivityGateTest {
    private fun c(t: Int, o: Int = 0) = G.classify(t, o)
    private val text = G.TYPE_CLASS_TEXT

    @Test fun password_variants_are_sensitive() {
        assertEquals(SENSITIVE, c(text or G.TYPE_TEXT_VARIATION_PASSWORD))
        assertEquals(SENSITIVE, c(text or G.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertEquals(SENSITIVE, c(text or G.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertEquals(SENSITIVE, c(G.TYPE_CLASS_NUMBER or G.TYPE_NUMBER_VARIATION_PASSWORD))
    }
    @Test fun no_personalized_learning_alone_and_combined() {
        assertEquals(SENSITIVE, c(text, G.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertEquals(SENSITIVE, c(text, G.IME_FLAG_NO_PERSONALIZED_LEARNING or 0x6))
    }
    @Test fun null_and_type_null_are_sensitive() {
        assertEquals(SENSITIVE, c(G.TYPE_NULL))
        assertEquals(SENSITIVE, G.classify(text, 0, hasEditorInfo = false))
    }
    @Test fun never_ai_package() {
        assertEquals(SENSITIVE, G.classify(text, 0, hostPackage = "x.bank", neverAi = setOf("x.bank")))
        assertEquals(NORMAL, G.classify(text, 0, hostPackage = "x.chat", neverAi = setOf("x.bank")))
    }
    @Test fun plain_email_uri_number_are_normal() {
        assertEquals(NORMAL, c(text))
        assertEquals(NORMAL, c(text or 0x20)) // email address
        assertEquals(NORMAL, c(text or 0x10)) // uri
        assertEquals(NORMAL, c(G.TYPE_CLASS_NUMBER))
        assertEquals(NORMAL, c(text or 0x00020000 /* multi-line flag */))
    }
}
