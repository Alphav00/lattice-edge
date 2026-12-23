package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RunnerSessionTest {
    private fun cli(dir: File, args: List<String>, lines: List<String>): Pair<Int, String> {
        val queue = ArrayDeque(lines)
        val printed = StringBuilder()
        val code = runCli(args + listOf("--dir", dir.path), { printed.appendLine(it) }, { queue.removeFirstOrNull() })
        return code to printed.toString()
    }

    private val graph = File(samplesDir(), "summarize-page.pc.json").path

    @Test fun summarize_page_runs_start_to_finish_by_copy_out() {
        val dir = Files.createTempDirectory("runner-session").toFile()
        val answers = listOf("Page text about owls.", ".", "Owls hunt at night.", ".", "Audit notes.", ".", "pass", ".", "pass")
        val (code, text) = cli(dir, listOf("run", graph, "--thread", "t1", "--input", "https://example.org"), answers)
        assertEquals(text, 0, code)
        assertTrue(text, text.contains("nothing leaves this machine"))
        assertTrue(text, text.contains("answer with one of: pass, fail"))
        assertTrue(text, text.contains("Finished at result"))
        assertTrue(text, text.contains("log verified"))
        val (logCode, log) = cli(dir, listOf("log", "t1"), emptyList())
        assertEquals(log, 0, logCode)
        assertTrue(log, log.contains("Hash chain verified"))
    }

    @Test fun quitting_pauses_and_the_same_command_resumes_without_redoing_steps() {
        val dir = Files.createTempDirectory("runner-session").toFile()
        val args = listOf("run", graph, "--thread", "t2", "--input", "https://example.org")
        val (paused, first) = cli(dir, args, listOf("Page text.", ".", "q"))
        assertEquals(first, 3, paused)
        assertTrue(first, first.contains("Paused"))
        val (done, second) = cli(dir, args, listOf("A summary.", ".", "Audit notes.", ".", "pass", ".", "pass"))
        assertEquals(second, 0, done)
        assertTrue(second, second.contains("Resuming thread"))
        assertTrue("fetch must not be asked again", !second.contains("== fetch"))
    }

    @Test fun a_fail_verdict_loops_back_then_passes() {
        val dir = Files.createTempDirectory("runner-session").toFile()
        val answers = listOf("Text.", ".", "Draft 1.", ".", "Audit 1.", ".", "fail", ".", "fail", "Draft 2.", ".", "Audit 2.", ".", "pass", ".", "pass")
        val (code, text) = cli(dir, listOf("run", graph, "--thread", "t3", "--input", "https://example.org"), answers)
        assertEquals(text, 0, code)
        assertEquals(text, 2, Regex("== summarize").findAll(text).count())
    }

    @Test fun rejecting_a_gate_ends_the_run_with_a_sealed_log() {
        val dir = Files.createTempDirectory("runner-session").toFile()
        val template = File(samplesDir(), "release-loop.template.json").path
        val (code, text) = cli(dir, listOf("run", template, "--thread", "t4", "--input", "Ship the chat header."), listOf("Two work orders.", ".", "r"))
        assertEquals(text, 1, code)
        assertTrue(text, text.contains("Chi rejected plan_gate"))
        val (logCode, _) = cli(dir, listOf("log", "t4"), emptyList())
        assertEquals(0, logCode)
    }

    @Test fun unknown_seat_is_refused_before_anything_runs() {
        val dir = Files.createTempDirectory("runner-session").toFile()
        val (code, text) = cli(dir, listOf("run", graph, "--seat", "cloud"), emptyList())
        assertEquals(text, 2, code)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }
}
