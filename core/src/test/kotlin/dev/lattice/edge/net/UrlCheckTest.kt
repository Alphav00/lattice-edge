package dev.lattice.edge.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Chi 2026-12-19: malformed addresses are refused before the approval prompt. Paired: refused vs. accepted. */
class UrlCheckTest {
    @Test fun a_good_https_address_passes_for_both_tools() {
        assertNull(UrlCheck.problem("https://example.com/", httpsOnly = true))
        assertNull(UrlCheck.problem("https://example.com/a?b=c%20d", httpsOnly = false))
    }

    @Test fun a_space_anywhere_is_refused_not_encoded() {
        for (u in listOf("https://exa mple.com/", "https://example.com/a b", " https://example.com/", "https://example.com/\t", "https://example.com/a\u00A0b")) {
            assertEquals(u, "The web address has a space or a hidden character in it.", UrlCheck.problem(u, httpsOnly = true))
        }
    }

    @Test fun http_is_refused_for_reading_but_may_be_opened() {
        assertNotNull(UrlCheck.problem("http://example.com/", httpsOnly = true))
        assertNull(UrlCheck.problem("http://example.com/", httpsOnly = false))
    }

    @Test fun empty_relative_other_scheme_and_user_info_are_refused() {
        for (u in listOf(null, "", "example.com", "/path", "javascript:alert(1)", "file:///etc/hosts", "https://user:pw@example.com/")) {
            assertNotNull(u.toString(), UrlCheck.problem(u, httpsOnly = false))
        }
    }

    @Test fun control_characters_are_refused() {
        assertNotNull(UrlCheck.problem("https://example.com/\u0000x", httpsOnly = true))
        assertNotNull(UrlCheck.problem("https://example.com/\nx", httpsOnly = true))
    }
}
