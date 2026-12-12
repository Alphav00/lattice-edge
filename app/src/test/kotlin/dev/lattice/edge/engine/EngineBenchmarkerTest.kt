package dev.lattice.edge.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
class EngineBenchmarkerTest {
    private fun run(ttft: Double, decode: Double) =
        BenchRun(ttftMs = ttft, prefillTokens = 256, decodeTokens = 128, prefillTps = 100.0, decodeTps = decode)

    /** The same gate shape as LitertlmSwitcher.exclusive, on the test scope. */
    private fun TestScope.gate(): (suspend () -> Unit) -> Boolean {
        val busy = AtomicBoolean(false)
        return { block ->
            if (!busy.compareAndSet(false, true)) {
                false
            } else {
                launch {
                    try { block() } catch (_: CancellationException) { } finally { busy.set(false) }
                }
                true
            }
        }
    }

    private fun target(label: String, runs: suspend () -> List<BenchRun>?) =
        EngineBenchmarker.Target(label, label.lowercase(), backend = { "cpu" }, modelFile = { "m.bin" }, run = runs)

    @Test
    fun both_engines_are_timed_in_order_and_logged() = runTest {
        val logged = mutableListOf<Pair<String, String>>()
        val order = mutableListOf<String>()
        val b = EngineBenchmarker(
            gate(),
            listOf(
                target("LiteRT-LM") { order += "a"; listOf(run(200.0, 30.0)) },
                target("GGUF") { order += "b"; listOf(run(800.0, 10.0)) },
            ),
        ) { e, d -> logged += e to d }

        assertTrue(b.start())
        advanceUntilIdle()

        assertEquals(listOf("a", "b"), order)
        assertEquals(listOf("litert-lm", "gguf"), logged.map { it.first })
        assertTrue(logged[1].second.startsWith("gguf cpu m.bin runs=1"))
        val lines = b.result.value!!.lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("LiteRT-LM: first token 200 ms"))
        assertTrue(lines[1].startsWith("GGUF: first token 800 ms"))
        assertFalse(b.running.value)
    }

    @Test
    fun a_missing_model_or_a_failure_does_not_stop_the_other_engine() = runTest {
        val b = EngineBenchmarker(
            gate(),
            listOf(
                target("LiteRT-LM") { error("NPU init failed") },
                target("GGUF") { null },
            ),
        ) { _, _ -> }
        b.start()
        advanceUntilIdle()
        assertEquals(listOf("LiteRT-LM: failed (NPU init failed)", "GGUF: no model to test"), b.result.value!!.lines())
    }

    @Test
    fun a_second_start_while_running_is_ignored() = runTest {
        val gate = CompletableDeferred<Unit>()
        val b = EngineBenchmarker(gate(), listOf(target("GGUF") { gate.await(); listOf(run(1.0, 1.0)) })) { _, _ -> }
        assertTrue(b.start())
        advanceUntilIdle()
        assertTrue(b.running.value)
        assertFalse(b.start())
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(b.running.value)
    }

    @Test
    fun cancel_stops_before_the_next_engine() = runTest {
        val hold = CompletableDeferred<Unit>()
        var secondRan = false
        val b = EngineBenchmarker(
            gate(),
            listOf(
                target("LiteRT-LM") { hold.await(); listOf(run(1.0, 1.0)) },
                target("GGUF") { secondRan = true; listOf(run(1.0, 1.0)) },
            ),
        ) { _, _ -> }
        b.start()
        advanceUntilIdle()
        b.cancel()
        advanceUntilIdle()
        assertFalse(secondRan)
        assertEquals("Stopped.", b.result.value!!.lines().last())
        assertFalse(b.running.value)
    }
}
