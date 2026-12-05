package dev.lattice.edge.ime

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
}
