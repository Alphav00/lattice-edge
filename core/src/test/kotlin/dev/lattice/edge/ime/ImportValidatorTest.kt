package dev.lattice.edge.ime

import dev.lattice.edge.hash.sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportValidatorTest {
    private fun v(s: String) = ImportValidator.validate(s.toByteArray())
    private fun rejected(s: String) = assertTrue(s, v(s) is ImportValidator.Result.Rejected)

    @Test fun rejects_bad_inputs() {
        rejected("""{"prompts":[],"extra":1}""")
        rejected("""{"prompts":[{"title":"a","body":"b","color":"red"}]}""")
        rejected("""{"prompts":[],"cloud_rules":[]}""")
        rejected("""{"never_ai_packages":["x"]}""")
        rejected("""{"allow_cloud_everywhere":true}""")
        rejected("""{"allowCloudEverywhere":true,"prompts":[]}""")
        rejected("""{"cloud_everywhere":true}""")
        rejected("""{"prompts":[{"title":"a"""")
        rejected("prompts:\n  - title: a\n") // YAML not accepted in this build
        rejected("""{"prompts":[{"title":"a","body":"${"x".repeat(8001)}"}]}""")
        rejected("""{"macros":[{"name":"m","fragment":"${"x".repeat(2001)}"}]}""")
        rejected("""{"prompts":[${(1..501).joinToString(",") { """{"title":"t","body":"b"}""" }}]}""")
        assertTrue(ImportValidator.validate(ByteArray(256 * 1024 + 1) { ' '.code.toByte() }) is ImportValidator.Result.Rejected)
    }

    @Test fun allow_cloud_forced_false_and_valid_import_ok() {
        val r = v("""{"version":1,"prompts":[{"title":"T","body":"B {{text}}","tags":["a"],"pinned":true,"allowCloud":true}],
            "macros":[{"name":"M","fragment":"F"}]}""") as ImportValidator.Result.Ok
        assertFalse(r.bundle.prompts.single().allowCloud)
        assertEquals(sha256("F"), r.bundle.macros.single().sourceHash)
        assertTrue(r.bundle.prompts.single().pinned)
    }

    @Test fun pinned_non_boolean_is_rejected() {
        // Quoted strings and unquoted wrong-case tokens (raw JSON text, not strings) must all be rejected.
        // `1` and `null` were already rejected on main; they stay as regression guards.
        for (bad in listOf("\"true\"", "\"false\"", "\"TRUE\"", "TRUE", "True", "FALSE", "1", "null")) {
            val r = v("""{"prompts":[{"title":"T","body":"B","pinned":$bad}]}""")
            assertTrue("pinned=$bad should be rejected, got $r", r is ImportValidator.Result.Rejected)
            assertEquals("prompts[0].pinned must be boolean", (r as ImportValidator.Result.Rejected).reason)
        }
        val no = v("""{"prompts":[{"title":"T","body":"B","pinned":false}]}""") as ImportValidator.Result.Ok
        assertFalse(no.bundle.prompts.single().pinned)
        val yes = v("""{"prompts":[{"title":"T","body":"B","pinned":true}]}""") as ImportValidator.Result.Ok
        assertTrue(yes.bundle.prompts.single().pinned)
    }

    /** A Windows-1252 export: "Résumé" stored as 52 E9 73 75 6D E9 (0xE9 is not valid UTF-8 here). */
    @Test fun a_file_that_is_not_utf8_is_rejected_not_silently_corrupted() {
        val bytes = """{"prompts":[{"title":"Résumé","body":"Résumé tips"}]}""".toByteArray(Charsets.ISO_8859_1)
        val res = ImportValidator.validate(bytes)
        assertTrue("Invalid UTF-8 imported with U+FFFD replacement: $res", res is ImportValidator.Result.Rejected)
        assertEquals("File is not valid UTF-8", (res as ImportValidator.Result.Rejected).reason)
    }

    @Test fun a_truncated_multibyte_sequence_is_rejected() {
        val bytes = """{"macros":[{"name":"x","fragment":"caf""".toByteArray() + byteArrayOf(0xC3.toByte()) + "\"}]}".toByteArray()
        val res = ImportValidator.validate(bytes)
        assertTrue("Truncated UTF-8 accepted: $res", res is ImportValidator.Result.Rejected)
        assertEquals("File is not valid UTF-8", (res as ImportValidator.Result.Rejected).reason)
    }

    /** Byte sequences a lenient decoder might accept but strict UTF-8 forbids, each inside an otherwise valid import. */
    @Test fun overlong_surrogate_and_above_max_code_point_are_rejected() {
        val cases = mapOf(
            "overlong '/' (C0 AF)" to byteArrayOf(0xC0.toByte(), 0xAF.toByte()),
            "encoded lone surrogate U+D800 (ED A0 80)" to byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            "code point above U+10FFFF (F4 90 80 80)" to byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()),
        )
        for ((label, seq) in cases) {
            val bytes = """{"prompts":[{"title":"T","body":"a""".toByteArray() + seq + "b\"}]}".toByteArray()
            val res = ImportValidator.validate(bytes)
            assertTrue("$label accepted: $res", res is ImportValidator.Result.Rejected)
            assertEquals("$label: wrong reason", "File is not valid UTF-8", (res as ImportValidator.Result.Rejected).reason)
        }
    }

    @Test fun valid_non_ascii_utf8_imports_unchanged() {
        val r = ImportValidator.validate("""{"prompts":[{"title":"Résumé","body":"Résumé tips 😀"}]}""".toByteArray(Charsets.UTF_8))
        assertTrue("Valid UTF-8 rejected: $r", r is ImportValidator.Result.Ok)
        val p = (r as ImportValidator.Result.Ok).bundle.prompts.single()
        assertEquals("Résumé", p.title)
        assertEquals("Résumé tips 😀", p.body)
    }

    @Test fun size_check_still_runs_before_decoding() {
        val r = ImportValidator.validate(ByteArray(256 * 1024 + 1) { 0xE9.toByte() })
        assertEquals("File over 256 KB", (r as ImportValidator.Result.Rejected).reason)
    }
}
