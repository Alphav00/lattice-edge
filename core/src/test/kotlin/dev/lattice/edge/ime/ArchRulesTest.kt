package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Spec 4.4 rule (source-level, no ArchUnit dependency): files in the IME ai/diff/library/views packages
 * must not reference KeyWriter or InputConnection. Only ime/FieldPortImpl and ime/KeyWriter touch the connection.
 */
class ArchRulesTest {
    companion object {
        val FORBIDDEN = listOf(Regex("\\bKeyWriter\\b"), Regex("\\bInputConnection\\b"), Regex("\\bcurrentInputConnection\\b"))
        fun violations(files: List<File>) = files.filter { f -> FORBIDDEN.any { it.containsMatchIn(f.readText()) } }
    }

    private fun imeDir(): File {
        var d = File("").absoluteFile
        while (!File(d, "app").isDirectory && d.parentFile != null) d = d.parentFile
        return File(d, "app/src/main/kotlin/dev/lattice/edge/ime")
    }

    @Test fun ai_diff_library_views_do_not_reach_key_writer_or_connection() {
        val dir = imeDir()
        assertTrue("IME source dir missing: $dir", dir.isDirectory)
        val guarded = listOf("ai", "diff", "library", "views").map { File(dir, it) }.filter { it.isDirectory }
            .flatMap { it.walk().filter { f -> f.extension == "kt" }.toList() }
        assertTrue("no guarded files found", guarded.isNotEmpty())
        assertEquals(emptyList<File>(), violations(guarded))
    }

    @Test fun rule_catches_a_violation_fixture() {
        val f = File(javaClass.classLoader.getResource("arch/Violation.kt.txt")!!.toURI())
        assertEquals(listOf(f), violations(listOf(f)))
    }

    /** Only ImeController.apply() may mint a DiffApproval (spec 4.4). */
    @Test fun only_controller_apply_calls_approve() {
        val files = imeDir().walk().filter { it.extension == "kt" }.toList()
        val callers = files.filter { Regex("\\.approve\\(").containsMatchIn(it.readText()) }
        assertEquals(listOf("ImeController.kt"), callers.map { it.name })
        val src = callers.single().readText()
        val applyBody = src.substringAfter("fun apply()").substringBefore("\n    fun ")
        assertEquals(1, Regex("\\.approve\\(").findAll(src).count())
        assertTrue(Regex("\\.approve\\(").containsMatchIn(applyBody))
    }
}
