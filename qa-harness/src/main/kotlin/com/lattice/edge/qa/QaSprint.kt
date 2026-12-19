package com.lattice.edge.qa

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Where a sprint is, for anything watching it. */
enum class QaPhase { IDLE, PREPARE, WARMUP, MEASURING, GOLDEN_SET, GATES, REPORTING, DONE, FAILED }

/** What the gates decided, and what could not be decided at all. */
data class GateResult(
    val evaluations: List<GateEvaluation>,
    val breachedCritical: List<GateEvaluation>,
    val notEvaluableCritical: List<GateEvaluation>,
    /** Every gate whose metric was missing, critical or not. */
    val notEvaluable: List<GateEvaluation>,
)

/** The flat metric names the gates read, and the comparison itself. */
object QaGates {
    fun metricMap(ai: AiMetrics, stability: StabilityMetrics): Map<String, Double> = buildMap {
        // A percentile over too few samples is mostly the slowest sample, so it is left out and its
        // gate reads as not evaluable (a critical one then fails the sprint) instead of deciding.
        ai.inferenceLatencyMs?.let { series ->
            if (series.enoughForPercentiles()) {
                put(QaMetric.P50_INFERENCE_LATENCY_MS, series.p50)
                put(QaMetric.P95_INFERENCE_LATENCY_MS, series.p95)
                put(QaMetric.P99_INFERENCE_LATENCY_MS, series.p99)
            }
            put(QaMetric.MIN_INFERENCE_LATENCY_MS, series.min)
            put(QaMetric.MAX_INFERENCE_LATENCY_MS, series.max)
        }
        ai.ttftMs?.takeIf { it.enoughForPercentiles() }?.let { series ->
            put(QaMetric.P50_TTFT_MS, series.p50)
            put(QaMetric.P95_TTFT_MS, series.p95)
            put(QaMetric.P99_TTFT_MS, series.p99)
        }
        ai.decodeTps?.takeIf { it.enoughForPercentiles() }?.let { series ->
            put(QaMetric.P05_DECODE_TPS, series.p05)
            put(QaMetric.P50_DECODE_TPS, series.p50)
            put(QaMetric.P95_DECODE_TPS, series.p95)
        }
        put(QaMetric.NATIVE_HEAP_DELTA_MB, ai.nativeHeapDeltaMb)
        ai.totalPssMb?.let { put(QaMetric.TOTAL_PSS_MB, it) }
        ai.goldenSetPassRate?.let { put(QaMetric.GOLDEN_SET_PASS_RATE, it) }
        put(QaMetric.FATAL_CRASH_COUNT, stability.fatalCrashCount.toDouble())
        stability.anrExitCount?.let { put(QaMetric.ANR_EXIT_COUNT, it.toDouble()) }
        stability.oomKillCount?.let { put(QaMetric.OOM_KILL_COUNT, it.toDouble()) }
        put(QaMetric.PEAK_THERMAL_STATUS, stability.peakThermalStatus.toDouble())
        put(QaMetric.TIME_IN_THROTTLED_STATE_MS, stability.timeInThrottledStateMs.toDouble())
        stability.estimatedDrainMah?.let { put(QaMetric.ESTIMATED_DRAIN_MAH, it) }
        // An errored iteration is counted, not hidden: the series above only hold the ones that worked.
        put(QaMetric.ITERATIONS_ATTEMPTED, ai.iterations.size.toDouble())
        put(QaMetric.ITERATIONS_COMPLETED, (ai.iterations.size - ai.failedIterations).toDouble())
        put(QaMetric.FAILED_ITERATION_COUNT, ai.failedIterations.toDouble())
    }

    private fun SeriesSummary.enoughForPercentiles(): Boolean =
        samples >= QaConfigLoader.MIN_ITERATIONS_FOR_PERCENTILES

    /** A gate whose metric is missing is reported as not evaluable, never as a pass. */
    fun evaluate(gates: List<PassGate>, metrics: Map<String, Double>): GateResult {
        val evaluations = gates.map { gate ->
            val observed = metrics[gate.metric]
            GateEvaluation(
                id = gate.id.ifBlank { gate.metric },
                metric = gate.metric,
                op = gate.op,
                limit = gate.limit,
                critical = gate.critical,
                observed = observed,
                breached = observed != null && gate.op.breaches(observed, gate.limit),
                evaluable = observed != null,
            )
        }
        return GateResult(
            evaluations = evaluations,
            breachedCritical = evaluations.filter { it.critical && it.breached },
            notEvaluableCritical = evaluations.filter { it.critical && !it.evaluable },
            notEvaluable = evaluations.filter { !it.evaluable },
        )
    }
}

data class QaSprintOutcome(val report: QaSprintReport, val receipt: DispatchReceipt)

/**
 * One QA sprint: warm up, measure, validate the golden set, judge the gates, write the evidence.
 *
 * The whole run sits inside one pinned set of sampling options, so warm-up, measured iterations and
 * the golden batch all see the same seed; the golden batch may pin its own. A critical gate that is
 * already breached ends the measured loop early, and a gate that cannot be evaluated at all fails
 * the sprint rather than passing it.
 */
class QaSprint(
    private val context: Context,
    private val testContext: Context,
    private val config: QaSprintConfig,
    sprintId: String,
    private val adapter: ModelAdapter,
    private val stability: SystemStabilityHook,
    private val fixedOptions: QaFixedOptions,
    private val dispatcher: QaReportDispatcher,
    /** True when this run put back the sampling settings of an earlier run that died. */
    private val settingsRecovered: Boolean = false,
) {
    private val sprintId = sprintId.replace(UNSAFE_IN_NAME, "_").take(MAX_SPRINT_ID).ifBlank { "sprint" }
    private val telemetry = AiTelemetryHook(context, adapter, config.sampling)

    private val _phase = MutableStateFlow(QaPhase.IDLE)
    val phase: StateFlow<QaPhase> = _phase.asStateFlow()

    suspend fun run(): QaSprintOutcome {
        val startedAtEpochMs = System.currentTimeMillis()
        val startedAtElapsed = SystemClock.elapsedRealtime()
        val device = deviceFacts()
        val workloadOptions = config.workload.toGenerationOptions()
        val samples = mutableListOf<IterationSample>()
        var info: AdapterInfo? = null
        var golden: GoldenSetResult? = null
        var abortReason: String? = null
        var alerted = false
        var stoppedMetrics: StabilityMetrics? = null

        try {
            val expectedMinSdk = config.deviceProfile.expectedMinSdk
            if (expectedMinSdk != null && Build.VERSION.SDK_INT < expectedMinSdk) {
                throw QaHarnessException("this device runs API ${Build.VERSION.SDK_INT}; the profile asks for $expectedMinSdk or newer")
            }

            _phase.value = QaPhase.PREPARE
            adapter.prepare()
            info = adapter.describe()
            val expectedModel = config.deviceProfile.expectedModelFile
            if (expectedModel != null && info.modelFile != null && info.modelFile != expectedModel) {
                throw QaHarnessException("the runtime loaded ${info.modelFile}; the profile asks for $expectedModel")
            }

            fixedOptions.withOptions(workloadOptions) {
                _phase.value = QaPhase.WARMUP
                repeat(config.warmupIterations) { index ->
                    telemetry.measure(config.workload.prompt, config.workload.systemPrompt, index, config.workload.mode)
                }

                _phase.value = QaPhase.MEASURING
                stability.startMonitoring()
                try {
                    for (index in 0 until config.measuredIterations) {
                        samples += telemetry.measure(
                            config.workload.prompt,
                            config.workload.systemPrompt,
                            index,
                            config.workload.mode,
                        )
                        if (samples.size >= config.gateMinSamples) {
                            val early = QaGates.evaluate(
                                config.passGates,
                                QaGates.metricMap(telemetry.summarize(samples, info, null), stability.metrics.value),
                            )
                            // Only a count may end the sprint early: a percentile over a handful of
                            // samples is mostly the slowest sample, and one slow turn would fail the run.
                            val earlyBreaches = early.breachedCritical.filter { it.metric in QaMetric.COUNT_METRICS }
                            if (earlyBreaches.isNotEmpty()) {
                                abortReason = "a critical gate was breached after iteration ${index + 1}"
                                if (config.dispatch.alertOnCritical) {
                                    // The breach is known now, so the alert does not wait for the report.
                                    dispatcher.alert(sprintId, earlyBreaches, device)
                                    alerted = true
                                }
                                return@withOptions
                            }
                        }
                    }
                } finally {
                    stability.stopMonitoring()
                }
            }

            if (config.goldenSet.enabled && abortReason == null) {
                _phase.value = QaPhase.GOLDEN_SET
                val vectors = GoldenSetLoader.load(testContext, config.goldenSet.source)
                val goldenOptions = workloadOptions.copy(seed = config.goldenSet.seed ?: workloadOptions.seed)
                fixedOptions.withOptions(goldenOptions) {
                    golden = telemetry.runGoldenSet(
                        vectors = vectors,
                        systemPrompt = config.workload.systemPrompt,
                        seed = goldenOptions.seed ?: 0,
                        echoOutputs = config.goldenSet.echoOutputsToLogcat,
                    )
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            abortReason = abortReason ?: "the sprint stopped early: ${t.javaClass.simpleName}: ${t.message}"
            Log.w(TAG, "qa sprint stopped early", t)
        } finally {
            // The native model must be torn down even when the sprint is cancelled.
            withContext(NonCancellable) {
                try {
                    adapter.release()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The numbers are already taken; a runtime that will not unload must not hide them.
                }
            }
            // Stopped here, not after the try, so a cancelled sprint also puts the crash handler back.
            stoppedMetrics = stability.stop()
        }

        val stabilityMetrics = checkNotNull(stoppedMetrics)
        val ai = telemetry.summarize(samples, info, golden)
        val metrics = QaGates.metricMap(ai, stabilityMetrics)
        _phase.value = QaPhase.GATES
        val gates = QaGates.evaluate(config.passGates, metrics)
        val criticalFailures = gates.breachedCritical + gates.notEvaluableCritical
        val failed = abortReason != null || criticalFailures.isNotEmpty()
        val verdict = if (failed) "FAIL" else "PASS"

        val report = QaSprintReport(
            sprintId = sprintId,
            verdict = verdict,
            startedAtEpochMs = startedAtEpochMs,
            finishedAtEpochMs = System.currentTimeMillis(),
            durationMs = SystemClock.elapsedRealtime() - startedAtElapsed,
            aborted = abortReason != null,
            abortReason = abortReason,
            device = device,
            run = runSummary(),
            ai = ai,
            stability = stabilityMetrics,
            metrics = metrics,
            gates = gates.evaluations,
            gatesBreachedCritical = gates.breachedCritical.size,
            gatesNotEvaluable = gates.notEvaluable.size,
            settingsRecovered = settingsRecovered,
            evidenceDir = runCatching { QaArtifacts.directory(context).absolutePath }.getOrNull(),
            webhookConfigured = dispatcher.webhookConfigured,
        )

        _phase.value = QaPhase.REPORTING
        val receipt = dispatcher.dispatch(report)
        if (!alerted && criticalFailures.isNotEmpty() && config.dispatch.alertOnCritical) {
            dispatcher.alert(sprintId, criticalFailures, device)
        }
        _phase.value = if (failed) QaPhase.FAILED else QaPhase.DONE
        return QaSprintOutcome(report, receipt)
    }

    private fun deviceFacts(): DeviceFacts {
        val am = context.getSystemService(ActivityManager::class.java)
        val info = am?.let { ActivityManager.MemoryInfo().also { memory -> it.getMemoryInfo(memory) } }
        return DeviceFacts(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
            abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
            totalMemMb = info?.totalMem?.let { it / BYTES_PER_MB },
            availMemMb = info?.availMem?.let { it / BYTES_PER_MB },
            lowMemory = info?.lowMemory,
        )
    }

    private fun runSummary(): QaRunSummary = QaRunSummary(
        adapter = adapter.id,
        mode = config.workload.mode,
        warmupIterations = config.warmupIterations,
        measuredIterations = config.measuredIterations,
        seed = config.workload.seed,
        maxTokens = config.workload.maxTokens,
        temperature = config.workload.temperature,
        topP = config.workload.topP,
        topK = config.workload.topK,
        repeatPenalty = config.workload.repeatPenalty,
        stop = config.workload.stop,
        thinking = config.workload.thinking,
        promptChars = config.workload.prompt.length,
        systemPromptChars = config.workload.systemPrompt?.length ?: 0,
        gateMinSamples = config.gateMinSamples,
        memoryIntervalMs = config.sampling.memoryIntervalMs,
        pssIntervalMs = config.sampling.pssIntervalMs,
        thermalPollIntervalMs = config.sampling.thermalPollIntervalMs,
        batterySampleIntervalMs = config.sampling.batterySampleIntervalMs,
    )

    private companion object {
        const val TAG = "LatticeQa"
        const val BYTES_PER_MB = 1024.0 * 1024.0
        const val MAX_SPRINT_ID = 64
        val UNSAFE_IN_NAME = Regex("[^A-Za-z0-9._-]")
    }
}
