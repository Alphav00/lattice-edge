package dev.lattice.edge.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job

/**
 * The Benchmark button (#144): times each local engine in turn with its own library's benchmark and
 * shows both on one card, so a GGUF build change can be compared against LiteRT-LM on the same phone.
 * Runs through [exclusive] (the LiteRT-LM card's one-task-at-a-time gate), so it never overlaps a
 * model switch, Load or Delete. Numbers only go to the Debug log.
 */
class EngineBenchmarker(
    /** Runs a task unless another card task is running; false means it was not started. */
    private val exclusive: (suspend () -> Unit) -> Boolean,
    private val engines: List<Target>,
    /** One Debug-log line per engine: kind "bench", detail from [EngineBench.line]. */
    private val log: (engine: String, detail: String) -> Unit,
) {
    /** One engine to time. [run] returns null when it has no usable model. */
    class Target(
        val label: String,
        val logName: String,
        val backend: suspend () -> String?,
        val modelFile: suspend () -> String?,
        val run: suspend () -> List<BenchRun>?,
    )

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _result = MutableStateFlow<String?>(null)
    /** The readout from the last benchmark, one line per engine, or null before the first. */
    val result: StateFlow<String?> = _result.asStateFlow()

    @Volatile private var job: Job? = null

    /** Starts a benchmark; false when another card task (or a benchmark) is already running. */
    fun start(): Boolean = exclusive {
        job = currentCoroutineContext().job
        _running.value = true
        val lines = mutableListOf<String>()
        try {
            for (t in engines) {
                _result.value = (lines + "${t.label}: running…").joinToString("\n")
                val line = try {
                    val runs = t.run()
                    val s = runs?.let(EngineBench::summarize)
                    if (s == null) {
                        "${t.label}: no model to test"
                    } else {
                        log(t.logName, EngineBench.line(t.logName, t.backend(), t.modelFile(), s))
                        EngineBench.readout(t.label, s)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "${t.label}: failed (${e.message ?: e.javaClass.simpleName})".take(MAX_LINE)
                }
                lines += line
                _result.value = lines.joinToString("\n")
            }
        } catch (e: CancellationException) {
            _result.value = (lines + "Stopped.").joinToString("\n")
            throw e
        } finally {
            _running.value = false
            job = null
        }
    }

    /** Stops a running benchmark after the current native run returns. */
    fun cancel() {
        job?.cancel()
    }

    private companion object {
        const val MAX_LINE = 160
    }
}
