package com.lattice.edge.qa

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.EngineBench
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/** One memory reading of this process. */
data class MemoryReading(
    val nativeHeapBytes: Long,
    /** Total proportional set size in kilobytes, or null when the platform would not answer. */
    val totalPssKb: Int?,
    val availMemBytes: Long?,
    val totalMemBytes: Long?,
    val lowMemory: Boolean?,
)

/**
 * Times the runtime the adapter wraps and reads what it costs.
 *
 * Latency comes from [SystemClock.elapsedRealtimeNanos], read by this class and never by the engine,
 * so warm-up, model load and first-token waits are all inside the number the gates see. Memory is
 * read before, during (peak) and after each iteration; the during reading is a background sampler,
 * because asking the platform for PSS costs milliseconds the decode loop should not pay.
 */
class AiTelemetryHook(
    context: Context,
    private val adapter: ModelAdapter,
    private val sampling: SamplingConfig,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
) {
    private val activityManager = context.applicationContext.getSystemService(ActivityManager::class.java)

    fun readNativeHeapBytes(): Long = Debug.getNativeHeapAllocatedSize()

    /**
     * Total PSS of this process from [android.os.Debug.MemoryInfo], which is the platform's own
     * per-process figure. [android.app.ActivityManager.MemoryInfo] has no PSS field, so it is only
     * read for the device-wide memory pressure below.
     */
    fun readTotalPssKb(): Int? {
        val am = activityManager ?: return null
        return runCatching { am.getProcessMemoryInfo(intArrayOf(Process.myPid())).firstOrNull()?.totalPss }.getOrNull()
    }

    fun readMemory(): MemoryReading {
        val info = activityManager?.let { am -> ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) } }
        return MemoryReading(
            nativeHeapBytes = readNativeHeapBytes(),
            totalPssKb = readTotalPssKb(),
            availMemBytes = info?.availMem,
            totalMemBytes = info?.totalMem,
            lowMemory = info?.lowMemory,
        )
    }

    /** One measured iteration. A runtime failure is kept as a sample with its exception class name. */
    suspend fun measure(
        prompt: String,
        systemPrompt: String?,
        index: Int,
        mode: QaMeasurementMode,
    ): IterationSample {
        val before = readMemory()
        val watcher = MemoryWatcher(sampling, ::readNativeHeapBytes, ::readTotalPssKb)
        watcher.start(before)
        val startNanos = clock()
        var firstOutputNanos = 0L
        var firstTokenNanos = 0L
        var replyChars = 0
        var thinkingChars = 0
        var failure: String? = null
        val output = StringBuilder()
        try {
            adapter.generate(prompt, systemPrompt).collect { token ->
                if (mode == QaMeasurementMode.AUTOREGRESSIVE) {
                    val now = clock()
                    if (firstOutputNanos == 0L) firstOutputNanos = now
                    if (!token.thinking && firstTokenNanos == 0L) firstTokenNanos = now
                }
                if (token.thinking) thinkingChars += token.text.length else replyChars += token.text.length
                output.append(token.text)
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            failure = t.javaClass.name
        } finally {
            watcher.stop()
        }
        val endNanos = clock()
        val after = readMemory()
        val peaks = watcher.peaks()

        val text = output.toString()
        val countedOutput = adapter.countTokens(text)
        val outputTokens = countedOutput ?: ContextBudget.estimate(text)
        val promptText = if (systemPrompt.isNullOrBlank()) prompt else "$systemPrompt\n$prompt"
        val countedPrompt = adapter.countTokens(promptText)
        val promptTokens = countedPrompt ?: ContextBudget.estimate(promptText)
        // The decode span starts at the first output of any kind, thinking included, like the app's
        // own turn statistics do; a span this short says nothing about a rate.
        val decodeSpanMs = if (firstOutputNanos > 0L) nanosToMs(endNanos - firstOutputNanos) else null
        val decodeTps = if (decodeSpanMs != null && decodeSpanMs >= MIN_DECODE_SPAN_MS && outputTokens >= 1) {
            outputTokens * 1000.0 / decodeSpanMs
        } else {
            null
        }

        return IterationSample(
            index = index,
            latencyMs = nanosToMs(endNanos - startNanos),
            ttftMs = if (firstTokenNanos > 0L) nanosToMs(firstTokenNanos - startNanos) else null,
            firstOutputMs = if (firstOutputNanos > 0L) nanosToMs(firstOutputNanos - startNanos) else null,
            decodeTps = decodeTps,
            promptTokens = promptTokens,
            outputTokens = outputTokens,
            outputChars = replyChars,
            thinkingChars = thinkingChars,
            tokensEstimated = countedOutput == null || countedPrompt == null,
            nativeHeapBeforeMb = bytesToMb(before.nativeHeapBytes),
            nativeHeapPeakMb = bytesToMb(max(before.nativeHeapBytes, peaks.nativeHeapBytes)),
            nativeHeapAfterMb = bytesToMb(after.nativeHeapBytes),
            pssBeforeMb = before.totalPssKb?.let(::kbToMb),
            pssPeakMb = peaks.pssKb?.let(::kbToMb),
            pssAfterMb = after.totalPssKb?.let(::kbToMb),
            error = failure,
        )
    }

    /** Reduces the measured iterations to the numbers the report and the gates use. */
    fun summarize(samples: List<IterationSample>, info: AdapterInfo?, golden: GoldenSetResult?): AiMetrics {
        val ok = samples.filter { it.error == null }
        return AiMetrics(
            adapter = info?.id ?: adapter.id,
            delegateBackend = info?.delegateBackend ?: "unknown",
            samplerApplied = info?.samplerApplied ?: false,
            samplerNote = info?.samplerNote,
            modelFile = info?.modelFile,
            contextTokens = info?.contextTokens,
            inferenceLatencyMs = ok.map { it.latencyMs }.seriesOrNull(),
            ttftMs = ok.mapNotNull { it.ttftMs }.seriesOrNull(),
            decodeTps = ok.mapNotNull { it.decodeTps }.seriesOrNull(),
            nativeHeapDeltaMb = ok.maxOfOrNull { max(0.0, it.nativeHeapPeakMb - it.nativeHeapBeforeMb) } ?: 0.0,
            totalPssMb = ok.mapNotNull { it.pssPeakMb }.maxOrNull(),
            goldenSetPassRate = golden?.passRate,
            goldenSet = golden,
            failedIterations = samples.count { it.error != null },
            iterations = samples,
        )
    }

    /**
     * Runs the fixed-seed validation batch and returns the pass rate. The batch runs under the
     * sprint's pinned [dev.lattice.edge.engine.GenerationOptions], so every vector sees the same
     * seed; the artifact keeps ids and counts only, never a prompt or a model reply.
     */
    suspend fun runGoldenSet(
        vectors: List<GoldenVector>,
        systemPrompt: String?,
        seed: Int,
        echoOutputs: Boolean,
    ): GoldenSetResult {
        if (vectors.isEmpty()) return GoldenSetResult(total = 0, passed = 0, passRate = 0.0, seed = seed)
        val results = vectors.map { vector ->
            val startNanos = clock()
            val output = StringBuilder()
            var failure: String? = null
            try {
                adapter.generate(vector.prompt, systemPrompt).collect { token ->
                    if (!token.thinking) output.append(token.text)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                failure = t.javaClass.name
            }
            val latencyMs = nanosToMs(clock() - startNanos)
            val text = output.toString()
            val passed = failure == null && matches(vector, text)
            if (echoOutputs) Log.i(TAG, "golden ${vector.id} passed=$passed output=$text")
            GoldenVectorResult(
                id = vector.id,
                passed = passed,
                match = vector.match,
                expectedChars = vector.expected.length,
                outputChars = text.length,
                outputTokens = adapter.countTokens(text) ?: ContextBudget.estimate(text),
                latencyMs = latencyMs,
                error = failure,
            )
        }
        val passedCount = results.count { it.passed }
        return GoldenSetResult(
            total = results.size,
            passed = passedCount,
            passRate = passedCount.toDouble() / results.size,
            seed = seed,
            results = results,
        )
    }

    private fun matches(vector: GoldenVector, output: String): Boolean {
        val actual = normalize(output)
        val expected = normalize(vector.expected)
        return when (vector.match) {
            GoldenMatch.EXACT -> actual == expected
            GoldenMatch.PREFIX -> actual.startsWith(expected)
            GoldenMatch.CONTAINS -> actual.contains(expected)
        }
    }

    /**
     * Trim, no whitespace at all, no trailing full stop, case-insensitive.
     *
     * Without the whitespace, "2, 3, 5, 7" and "2,3,5,7" are the same answer, which is the
     * difference between a golden vector that passes and one that fails on the model's formatting.
     */
    private fun normalize(text: String): String =
        text.trim().replace(WHITESPACE, "").removeSuffix(".").lowercase()

    private fun List<Double>.seriesOrNull(): SeriesSummary? {
        if (isEmpty()) return null
        return SeriesSummary(
            samples = size,
            min = min(),
            p05 = EngineBench.quantile(this, 0.05),
            p50 = EngineBench.quantile(this, 0.50),
            p95 = EngineBench.quantile(this, 0.95),
            p99 = EngineBench.quantile(this, 0.99),
            max = max(),
        )
    }

    private companion object {
        const val TAG = "LatticeQa"
        /** The app's own floor for a rate it can trust ([dev.lattice.edge.engine.TurnStats]). */
        const val MIN_DECODE_SPAN_MS = 50.0
        const val BYTES_PER_MB = 1024.0 * 1024.0
        const val KB_PER_MB = 1024.0
        val WHITESPACE = Regex("\\s+")
    }
}

private fun nanosToMs(nanos: Long): Double = nanos / 1_000_000.0

private fun bytesToMb(bytes: Long): Double = bytes / (1024.0 * 1024.0)

private fun kbToMb(kilobytes: Int): Double = kilobytes / 1024.0

private data class MemoryPeaks(val nativeHeapBytes: Long, val pssKb: Int?)

/** Samples the two memory figures while an iteration runs, and keeps their peaks. */
private class MemoryWatcher(
    private val sampling: SamplingConfig,
    private val readNativeHeap: () -> Long,
    private val readPssKb: () -> Int?,
) {
    private val nativePeak = AtomicLong(0)
    private val pssPeak = AtomicInteger(NO_PSS)
    private var scope: CoroutineScope? = null

    fun start(seed: MemoryReading) {
        nativePeak.set(seed.nativeHeapBytes)
        seed.totalPssKb?.let { pssPeak.set(it) }
        val watcher = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = watcher
        watcher.launch {
            while (true) {
                delay(sampling.memoryIntervalMs)
                val bytes = readNativeHeap()
                nativePeak.updateAndGet { max(it, bytes) }
            }
        }
        watcher.launch {
            while (true) {
                delay(sampling.pssIntervalMs)
                val kilobytes = readPssKb() ?: continue
                pssPeak.updateAndGet { max(it, kilobytes) }
            }
        }
    }

    fun stop() {
        scope?.cancel()
        scope = null
    }

    fun peaks(): MemoryPeaks = MemoryPeaks(nativePeak.get(), pssPeak.get().takeIf { it != NO_PSS })

    private companion object {
        const val NO_PSS = Int.MIN_VALUE
    }
}
