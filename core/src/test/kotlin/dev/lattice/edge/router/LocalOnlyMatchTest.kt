package dev.lattice.edge.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini audit r1 of the web tools gate: every encoding it named must still be caught. */
class LocalOnlyMatchTest {
    private val v = listOf("Locker 2141", "Maple Street 9", "a+b secret")

    private fun caught(args: String) = LocalOnlyMatch.carries(v, args)

    @Test fun plain_and_case() {
        assertTrue(caught("""{"query":"where is LOCKER 2141"}"""))
        assertFalse(caught("""{"query":"weather in Lisbon"}"""))
    }

    @Test fun plus_as_space_and_plus_kept() {
        assertTrue(caught("""{"url":"https://x.example/?q=Maple+Street+9"}"""))
        assertTrue(caught("""{"url":"https://x.example/?q=a%2Bb+secret"}"""))
        assertTrue(caught("""{"query":"a+b secret"}"""))
    }

    @Test fun json_unicode_and_control_escapes() {
        assertTrue(caught("""{"query":"\u004cocker\u00202141"}"""))
        assertTrue(caught("""{"query":"Maple\tStreet\n9"}"""))
        assertTrue(caught("""{"query":"Maple\r\nStreet 9"}"""))
    }

    @Test fun double_and_triple_percent_encoding() {
        assertTrue(caught("""{"url":"https://x.example/?q=Locker%25202141"}"""))
        assertTrue(caught("""{"url":"https://x.example/?q=Locker%2525202141"}"""))
        assertTrue(caught("""{"url":"https://x.example/?q=%4C%6F%63%6B%65%72%202141"}"""))
    }

    @Test fun escaped_backslash_before_n_is_not_a_newline() {
        // JSON "\\n" is a backslash then n: the value "C:\new" must match, a newline must not be invented.
        assertTrue(LocalOnlyMatch.carries(listOf("C:\\new folder"), """{"path":"C:\\new folder"}"""))
        assertFalse(LocalOnlyMatch.carries(listOf("C:\nnew"), """{"path":"C:\\new"}"""))
    }

    @Test fun broken_json_is_still_read() {
        assertTrue(caught("""{"query":"\u004cocker 2141"""))
        assertTrue(caught("""q=Maple%2BStreet+9 trailing %"""))
    }

    @Test fun percent_decode_is_lenient_and_utf8() {
        assertEquals("100% sure", LocalOnlyMatch.percentDecode("100% sure", true))
        assertEquals("é", LocalOnlyMatch.percentDecode("%C3%A9", false))
        assertEquals("a+b", LocalOnlyMatch.percentDecode("a+b", false))
        assertEquals("a b", LocalOnlyMatch.percentDecode("a+b", true))
    }

    @Test fun nothing_masked_never_blocks() {
        assertFalse(LocalOnlyMatch.carries(emptyList(), """{"query":"anything"}"""))
        assertFalse(LocalOnlyMatch.carries(listOf("  "), """{"query":"anything"}"""))
    }
}
