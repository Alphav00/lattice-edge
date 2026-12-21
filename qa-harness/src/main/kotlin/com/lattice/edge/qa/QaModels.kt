package com.lattice.edge.qa

import android.content.Context
import android.os.PowerManager
import dev.lattice.edge.engine.GenerationOptions
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import java.io.File
import java.io.IOException
import java.net.URI

/** The configuration or artifact does not say what this build understands. */
class QaConfigException(message: String) : IllegalArgumentException(message)

/** The harness could not do what the sprint asked for (no model, a runtime that refused, ...). */
class QaHarnessException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Schema tags written into every artifact, so a reader can tell which format it holds. */
object QaSchema {
    const val SPRINT_CONFIG = "lattice.qa.sprint/1"
    const val GOLDEN_SET = "lattice.qa.golden/1"
    const val REPORT = "lattice.qa.report/1"
    const val ALERT = "lattice.qa.alert/1"
}

/** The runtime adapters the runner can plug in. */
object QaAdapter {
    const val LITERT = "litert"
    const val LLAMACPP = "llamacpp"
    val ALL: Set<String> = setOf(LITERT, LLAMACPP)
}

/**
 * Gate-able metric names. A gate that names anything else is rejected when the config is parsed, so a
 * typo fails the run instead of silently never breaching.
 */
object QaMetric {
    const val P50_INFERENCE_LATENCY_MS = "p50_inference_latency_ms"
    const val P95_INFERENCE_LATENCY_MS = "p95_inference_latency_ms"
    const val P99_INFERENCE_LATENCY_MS = "p99_inference_latency_ms"
    const val MIN_INFERENCE_LATENCY_MS = "min_inference_latency_ms"
    const val MAX_INFERENCE_LATENCY_MS = "max_inference_latency_ms"
    const val P50_TTFT_MS = "p50_ttft_ms"
    const val P95_TTFT_MS = "p95_ttft_ms"
    const val P99_TTFT_MS = "p99_ttft_ms"
    const val P05_DECODE_TPS = "p05_decode_tps"
    const val P50_DECODE_TPS = "p50_decode_tps"
    const val P95_DECODE_TPS = "p95_decode_tps"
    const val NATIVE_HEAP_DELTA_MB = "native_heap_delta_mb"
    const val TOTAL_PSS_MB = "total_pss_mb"
    const val GOLDEN_SET_PASS_RATE = "golden_set_pass_rate"
    const val FATAL_CRASH_COUNT = "fatal_crash_count"
    const val ANR_EXIT_COUNT = "anr_exit_count"
    const val OOM_KILL_COUNT = "oom_kill_count"
    const val PEAK_THERMAL_STATUS = "peak_thermal_status"
    const val TIME_IN_THROTTLED_STATE_MS = "time_in_throttled_state_ms"
    const val ESTIMATED_DRAIN_MAH = "estimated_drain_mah"
    const val ITERATIONS_COMPLETED = "iterations_completed"
    /** Measured iterations that ended in an error. */
    const val FAILED_ITERATION_COUNT = "failed_iteration_count"
    /** Measured iterations that were started, successful or not. */
    const val ITERATIONS_ATTEMPTED = "iterations_attempted"

    /** Metrics that only exist when tokens are timed one by one ([QaMeasurementMode.AUTOREGRESSIVE]). */
    val STREAMING_ONLY: Set<String> = setOf(
        P50_TTFT_MS, P95_TTFT_MS, P99_TTFT_MS, P05_DECODE_TPS, P50_DECODE_TPS, P95_DECODE_TPS,
    )

    /**
     * Metrics that count events instead of measuring a distribution. A breach of one of these means
     * something went wrong, so it may end a sprint early; a percentile gate waits for the whole run.
     */
    val COUNT_METRICS: Set<String> = setOf(
        FAILED_ITERATION_COUNT, FATAL_CRASH_COUNT, ANR_EXIT_COUNT, OOM_KILL_COUNT,
    )

    /** Metrics that are a percentile of a series, so they need a real number of samples behind them. */
    val PERCENTILE_METRICS: Set<String> = setOf(
        P50_INFERENCE_LATENCY_MS, P95_INFERENCE_LATENCY_MS, P99_INFERENCE_LATENCY_MS,
        P50_TTFT_MS, P95_TTFT_MS, P99_TTFT_MS,
        P05_DECODE_TPS, P50_DECODE_TPS, P95_DECODE_TPS,
    )

    val ALL: Set<String> = setOf(
        P50_INFERENCE_LATENCY_MS, P95_INFERENCE_LATENCY_MS, P99_INFERENCE_LATENCY_MS,
        MIN_INFERENCE_LATENCY_MS, MAX_INFERENCE_LATENCY_MS,
        P50_TTFT_MS, P95_TTFT_MS, P99_TTFT_MS,
        P05_DECODE_TPS, P50_DECODE_TPS, P95_DECODE_TPS,
        NATIVE_HEAP_DELTA_MB, TOTAL_PSS_MB, GOLDEN_SET_PASS_RATE,
        FATAL_CRASH_COUNT, ANR_EXIT_COUNT, OOM_KILL_COUNT,
        PEAK_THERMAL_STATUS, TIME_IN_THROTTLED_STATE_MS, ESTIMATED_DRAIN_MAH,
        ITERATIONS_COMPLETED, FAILED_ITERATION_COUNT, ITERATIONS_ATTEMPTED,
    )
}

/** Thermal status words, so the config and the artifact never carry a bare platform integer. */
object QaThermal {
    val THROTTLED_CHOICES: List<String> = listOf("LIGHT", "MODERATE", "SEVERE", "CRITICAL", "EMERGENCY")

    fun name(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "NONE"
        PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
        PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
        PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
        else -> "UNKNOWN"
    }

    /** The platform constant for a config word, or null when the word is not a throttling level. */
    fun fromName(name: String): Int? = when (name.uppercase()) {
        "LIGHT" -> PowerManager.THERMAL_STATUS_LIGHT
        "MODERATE" -> PowerManager.THERMAL_STATUS_MODERATE
        "SEVERE" -> PowerManager.THERMAL_STATUS_SEVERE
        "CRITICAL" -> PowerManager.THERMAL_STATUS_CRITICAL
        "EMERGENCY" -> PowerManager.THERMAL_STATUS_EMERGENCY
        else -> null
    }
}

/**
 * How one iteration is timed. [SINGLE_PASS] reads the clock only at the start and the end, so the
 * latency carries no observer cost; [AUTOREGRESSIVE] also stamps every token, which is what
 * [QaMetric.STREAMING_ONLY] metrics need.
 */
@Serializable
enum class QaMeasurementMode {
    @SerialName("single_pass")
    SINGLE_PASS,

    @SerialName("autoregressive")
    AUTOREGRESSIVE,
}

/** The comparison that breaches a gate: [GT] fails when observed > limit, and so on. */
@Serializable
enum class GateOp {
    @SerialName("gt") GT,
    @SerialName("gte") GTE,
    @SerialName("lt") LT,
    @SerialName("lte") LTE,
    @SerialName("eq") EQ,
    @SerialName("neq") NEQ;

    fun breaches(observed: Double, limit: Double): Boolean = when (this) {
        GT -> observed > limit
        GTE -> observed >= limit
        LT -> observed < limit
        LTE -> observed <= limit
        EQ -> observed == limit
        NEQ -> observed != limit
    }

    val symbol: String
        get() = when (this) {
            GT -> ">"
            GTE -> ">="
            LT -> "<"
            LTE -> "<="
            EQ -> "=="
            NEQ -> "!="
        }
}

/** How a golden vector's expected text is compared with what the model produced. */
@Serializable
enum class GoldenMatch {
    @SerialName("exact") EXACT,
    @SerialName("prefix") PREFIX,
    @SerialName("contains") CONTAINS,
}

@Serializable
data class DeviceProfile(
    val name: String = "unknown",
    /** [QaAdapter.LITERT] or [QaAdapter.LLAMACPP]; an instrumentation argument can override it. */
    val adapter: String = QaAdapter.LITERT,
    /** Refuse to run on an older platform than this, when set. */
    val expectedMinSdk: Int? = null,
    /** Refuse to run against another model file name, when set. */
    val expectedModelFile: String? = null,
)

/** The prompt and sampling the sprint runs. Everything here is harness input, never user content. */
@Serializable
data class Workload(
    /** Sent as a SYSTEM message, which replaces the app's identity line so runs are comparable. */
    val systemPrompt: String? = null,
    val prompt: String = "Reply with the word ready.",
    val mode: QaMeasurementMode = QaMeasurementMode.AUTOREGRESSIVE,
    val maxTokens: Int = 64,
    val temperature: Double = 0.0,
    val topP: Double? = null,
    val topK: Int? = null,
    val repeatPenalty: Double? = null,
    /** The fixed seed of the whole sprint; the golden batch may pin its own. */
    val seed: Int = 1,
    val stop: List<String> = emptyList(),
    val thinking: Boolean? = null,
) {
    fun toGenerationOptions(): GenerationOptions = GenerationOptions(
        temperature = temperature,
        topP = topP,
        topK = topK,
        maxTokens = maxTokens,
        repeatPenalty = repeatPenalty,
        seed = seed,
        stop = stop,
        thinking = thinking,
    ).clamped()
}

@Serializable
data class GoldenSetConfig(
    val enabled: Boolean = true,
    /** An asset name in the test APK, or an absolute path pushed to the device. */
    val source: String = "golden_vectors.json",
    /** Defaults to [Workload.seed]. */
    val seed: Int? = null,
    /**
     * Logs each vector's output to logcat so the expected text can be re-recorded. Off by default:
     * the artifact never holds model output.
     */
    val echoOutputsToLogcat: Boolean = false,
)

@Serializable
data class SamplingConfig(
    /** Native heap is cheap to read, so it is sampled often. */
    val memoryIntervalMs: Long = 250,
    /** Total PSS costs a system call per sample, so it is sampled less often. */
    val pssIntervalMs: Long = 1_000,
    val thermalPollIntervalMs: Long = 1_000,
    val batterySampleIntervalMs: Long = 1_000,
    /** Thermal status from which the device counts as throttled; see [QaThermal.THROTTLED_CHOICES]. */
    val throttledFromStatus: String = "LIGHT",
    val exitHistoryLimit: Int = 16,
)

@Serializable
data class DispatchConfig(
    /** Absent means local evidence only; an instrumentation argument can supply it. */
    val webhookUrl: String? = null,
    val timeoutMs: Long = 10_000,
    val alertOnCritical: Boolean = true,
)

@Serializable
data class PassGate(
    val id: String = "",
    val metric: String,
    val op: GateOp,
    val limit: Double,
    val critical: Boolean = true,
)

@Serializable
data class QaSprintConfig(
    val schema: String = QaSchema.SPRINT_CONFIG,
    val sprintId: String? = null,
    val deviceProfile: DeviceProfile = DeviceProfile(),
    val warmupIterations: Int = 2,
    val measuredIterations: Int = 10,
    val workload: Workload = Workload(),
    val goldenSet: GoldenSetConfig = GoldenSetConfig(),
    val sampling: SamplingConfig = SamplingConfig(),
    val dispatch: DispatchConfig = DispatchConfig(),
    /** Iterations to collect before a critical latency gate may end the sprint early. */
    val gateMinSamples: Int = 3,
    val passGates: List<PassGate> = emptyList(),
)

@Serializable
data class GoldenSetFile(
    val schema: String = QaSchema.GOLDEN_SET,
    val vectors: List<GoldenVector> = emptyList(),
)

@Serializable
data class GoldenVector(
    val id: String,
    val prompt: String,
    val expected: String,
    val match: GoldenMatch = GoldenMatch.EXACT,
)

/** One vector's verdict. Numbers only: no prompt, no expected text, no model output. */
@Serializable
data class GoldenVectorResult(
    val id: String,
    val passed: Boolean,
    val match: GoldenMatch,
    val expectedChars: Int,
    val outputChars: Int,
    val outputTokens: Int,
    val latencyMs: Double,
    val error: String? = null,
)

@Serializable
data class GoldenSetResult(
    val total: Int,
    val passed: Int,
    val passRate: Double,
    val seed: Int,
    val results: List<GoldenVectorResult> = emptyList(),
)

/** One measured iteration. Times are milliseconds, sizes are megabytes, counts are tokens. */
@Serializable
data class IterationSample(
    val index: Int,
    val latencyMs: Double,
    val ttftMs: Double? = null,
    val firstOutputMs: Double? = null,
    val decodeTps: Double? = null,
    val promptTokens: Int = 0,
    val outputTokens: Int = 0,
    val outputChars: Int = 0,
    val thinkingChars: Int = 0,
    val tokensEstimated: Boolean = true,
    val nativeHeapBeforeMb: Double = 0.0,
    val nativeHeapPeakMb: Double = 0.0,
    val nativeHeapAfterMb: Double = 0.0,
    val pssBeforeMb: Double? = null,
    val pssPeakMb: Double? = null,
    val pssAfterMb: Double? = null,
    val error: String? = null,
)

/** One measure across the measured iterations. */
@Serializable
data class SeriesSummary(
    val samples: Int,
    val min: Double,
    val p05: Double,
    val p50: Double,
    val p95: Double,
    val p99: Double,
    val max: Double,
)

@Serializable
data class AiMetrics(
    val adapter: String,
    val delegateBackend: String,
    /** False when the runtime keeps its own sampler, so the sprint's seed and temperature are not used. */
    val samplerApplied: Boolean = true,
    val samplerNote: String? = null,
    val modelFile: String? = null,
    val contextTokens: Int? = null,
    val inferenceLatencyMs: SeriesSummary? = null,
    val ttftMs: SeriesSummary? = null,
    val decodeTps: SeriesSummary? = null,
    val nativeHeapDeltaMb: Double = 0.0,
    val totalPssMb: Double? = null,
    val goldenSetPassRate: Double? = null,
    val goldenSet: GoldenSetResult? = null,
    /** Measured iterations that ended in an error; the series above only hold the ones that did not. */
    val failedIterations: Int = 0,
    val iterations: List<IterationSample> = emptyList(),
)

/** What the platform could say about earlier deaths of this app's process. */
@Serializable
data class ExitHistory(
    /** False on API 29, where the platform keeps no exit history. */
    val supported: Boolean,
    val records: Int = 0,
    /** How many of the records fall inside the window the exit history is read over. */
    val recordsInWindow: Int = 0,
    /** When that window starts: the end of the last report that was written. */
    val windowStartEpochMs: Long? = null,
    val latestEpochMs: Long? = null,
    val latestReason: String? = null,
    /** False when a low-memory kill is only visible as a signal, which [oomInferredFromSignal] counts. */
    val lowMemoryKillReporting: Boolean? = null,
    val oomInferredFromSignal: Int = 0,
    val historicalCrashCount: Int = 0,
)

@Serializable
data class StabilityMetrics(
    /** Uncaught exceptions this process saw during the sprint. */
    val fatalCrashCount: Int = 0,
    /** Exception class names only, never a message. */
    val crashTypes: List<String> = emptyList(),
    val anrExitCount: Int? = null,
    val oomKillCount: Int? = null,
    val exitHistory: ExitHistory = ExitHistory(supported = false),
    val peakThermalStatus: Int = 0,
    val peakThermalStatusName: String = "NONE",
    val timeInThrottledStateMs: Long = 0,
    val throttledFromStatus: String = "LIGHT",
    val thermalEvents: Int = 0,
    val estimatedDrainMah: Double? = null,
    val batterySamples: Int = 0,
    val batteryCurrentSupported: Boolean = false,
    /** True while the battery is charging, when the current says nothing about drain. */
    val batteryCharging: Boolean = false,
    /** Crashes an earlier run left behind, found as markers in the evidence folder. */
    val unreportedCrashCount: Int = 0,
)

@Serializable
data class DeviceFacts(
    val manufacturer: String,
    val model: String,
    val device: String,
    val sdkInt: Int,
    val buildFingerprint: String,
    val abi: String,
    val totalMemMb: Double? = null,
    val availMemMb: Double? = null,
    val lowMemory: Boolean? = null,
)

/** The knobs a reader needs to reproduce the run, without the prompt text. */
@Serializable
data class QaRunSummary(
    val adapter: String,
    val mode: QaMeasurementMode,
    val warmupIterations: Int,
    val measuredIterations: Int,
    val seed: Int,
    val maxTokens: Int,
    val temperature: Double,
    val topP: Double? = null,
    val topK: Int? = null,
    val repeatPenalty: Double? = null,
    val stop: List<String> = emptyList(),
    val thinking: Boolean? = null,
    val promptChars: Int,
    val systemPromptChars: Int,
    val gateMinSamples: Int,
    val memoryIntervalMs: Long,
    val pssIntervalMs: Long,
    val thermalPollIntervalMs: Long,
    val batterySampleIntervalMs: Long,
)

@Serializable
data class GateEvaluation(
    val id: String,
    val metric: String,
    val op: GateOp,
    val limit: Double,
    val critical: Boolean,
    val observed: Double? = null,
    val breached: Boolean = false,
    /** False when the metric was not produced (an unsupported platform API, a disabled feature). */
    val evaluable: Boolean = true,
)

@Serializable
data class QaSprintReport(
    val schema: String = QaSchema.REPORT,
    val sprintId: String,
    /** "PASS" or "FAIL". */
    val verdict: String,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long,
    val durationMs: Long,
    val aborted: Boolean = false,
    val abortReason: String? = null,
    val device: DeviceFacts,
    val run: QaRunSummary,
    val ai: AiMetrics,
    val stability: StabilityMetrics,
    val metrics: Map<String, Double> = emptyMap(),
    val gates: List<GateEvaluation> = emptyList(),
    /** Critical gates that were breached. */
    val gatesBreachedCritical: Int = 0,
    /** Gates whose metric was not produced, so they could not decide anything. */
    val gatesNotEvaluable: Int = 0,
    /** True when this run put back the sampling settings of an earlier run that died. */
    val settingsRecovered: Boolean = false,
    val evidenceDir: String? = null,
    val webhookConfigured: Boolean = false,
)

/** Written the moment a crash is seen, before the process dies. Class name only. */
@Serializable
data class CrashMarker(
    val schema: String = "lattice.qa.crash/1",
    val atEpochMs: Long,
    val exceptionType: String,
)

@Serializable
data class QaAlert(
    val schema: String = QaSchema.ALERT,
    val priority: String = "high",
    val sprintId: String,
    val atEpochMs: Long,
    val breaches: List<GateEvaluation>,
    val device: DeviceFacts,
)

/** Snake-case JSON for every artifact, matching the names the sprint config and the gates use. */
object QaJson {
    @OptIn(ExperimentalSerializationApi::class)
    val codec: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
        namingStrategy = JsonNamingStrategy.SnakeCase
    }

    inline fun <reified T> encode(value: T): String = codec.encodeToString(value)

    inline fun <reified T> decode(text: String): T = codec.decodeFromString(text)
}

/** The webhook rule the config and the command line share: an http or https URI that names a host. */
object QaWebhook {
    /** What is wrong with the URL, or null when it can be used. */
    fun problem(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return "is not a URI"
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return "must be an http or https URI"
        if (uri.host.isNullOrBlank()) return "must name a host"
        return null
    }
}

object QaConfigLoader {
    /** A percentile over fewer samples than this is mostly the slowest sample. */
    const val MIN_ITERATIONS_FOR_PERCENTILES = 10

    /** Reads [source] as an absolute device path, or as an asset of the test APK. */
    fun readText(context: Context, source: String): String {
        if (source.isBlank()) throw QaConfigException("no source given")
        val file = File(source)
        if (file.isAbsolute) {
            if (!file.isFile) throw QaConfigException("file not found on the device")
            return try {
                file.readText(Charsets.UTF_8)
            } catch (e: IOException) {
                throw QaConfigException("cannot read the file: ${e.javaClass.simpleName}")
            }
        }
        return try {
            context.assets.open(source).bufferedReader().use { it.readText() }
        } catch (e: IOException) {
            throw QaConfigException("asset not found in the test APK")
        }
    }

    fun parse(text: String): QaSprintConfig {
        val config = try {
            QaJson.decode<QaSprintConfig>(text)
        } catch (e: SerializationException) {
            throw QaConfigException("the sprint config is not valid JSON for this schema: ${e.message}")
        }
        return validate(config)
    }

    fun load(context: Context, source: String): QaSprintConfig = parse(readText(context, source))

    fun validate(config: QaSprintConfig): QaSprintConfig {
        need(config.schema == QaSchema.SPRINT_CONFIG, "unexpected schema, expected ${QaSchema.SPRINT_CONFIG}")
        need(config.warmupIterations in 0..100, "warmup_iterations must be 0..100")
        need(config.measuredIterations in 1..1_000, "measured_iterations must be 1..1000")
        need(config.gateMinSamples in 1..config.measuredIterations, "gate_min_samples must be 1..measured_iterations")
        need(config.deviceProfile.adapter in QaAdapter.ALL, "device_profile.adapter must be one of ${QaAdapter.ALL}")
        config.deviceProfile.expectedMinSdk?.let { need(it in 1..100, "device_profile.expected_min_sdk is out of range") }

        val w = config.workload
        need(w.prompt.isNotBlank(), "workload.prompt must not be blank")
        need(w.maxTokens in GenerationOptions.RANGES.maxTokens, "workload.max_tokens must be in ${GenerationOptions.RANGES.maxTokens}")
        need(w.temperature in GenerationOptions.RANGES.temperature, "workload.temperature must be in ${GenerationOptions.RANGES.temperature}")
        w.topP?.let { need(it in GenerationOptions.RANGES.topP, "workload.top_p must be in ${GenerationOptions.RANGES.topP}") }
        w.topK?.let { need(it in GenerationOptions.RANGES.topK, "workload.top_k must be in ${GenerationOptions.RANGES.topK}") }
        w.repeatPenalty?.let { need(it in GenerationOptions.RANGES.repeatPenalty, "workload.repeat_penalty must be in ${GenerationOptions.RANGES.repeatPenalty}") }
        need(w.seed >= 0, "workload.seed must not be negative")
        need(w.stop.size <= GenerationOptions.MAX_STOP, "workload.stop holds at most ${GenerationOptions.MAX_STOP} entries")
        need(w.stop.none { it.isEmpty() }, "workload.stop must not hold an empty string")

        val s = config.sampling
        need(s.memoryIntervalMs in 10..60_000, "sampling.memory_interval_ms must be 10..60000")
        need(s.pssIntervalMs in 100..60_000, "sampling.pss_interval_ms must be 100..60000")
        need(s.thermalPollIntervalMs in 100..60_000, "sampling.thermal_poll_interval_ms must be 100..60000")
        need(s.batterySampleIntervalMs in 100..60_000, "sampling.battery_sample_interval_ms must be 100..60000")
        need(QaThermal.fromName(s.throttledFromStatus) != null, "sampling.throttled_from_status must be one of ${QaThermal.THROTTLED_CHOICES}")
        need(s.exitHistoryLimit in 1..100, "sampling.exit_history_limit must be 1..100")

        if (config.goldenSet.enabled) {
            need(config.goldenSet.source.isNotBlank(), "golden_set.source must not be blank")
            config.goldenSet.seed?.let { need(it >= 0, "golden_set.seed must not be negative") }
        }

        need(config.dispatch.timeoutMs in 100..120_000, "dispatch.timeout_ms must be 100..120000")
        config.dispatch.webhookUrl?.let { url ->
            val problem = QaWebhook.problem(url)
            need(problem == null, "dispatch.webhook_url ${problem ?: "is not a usable URI"}")
        }

        need(config.passGates.isNotEmpty(), "pass_gates must hold at least one gate")
        val ids = mutableSetOf<String>()
        for (gate in config.passGates) {
            val id = gate.id.ifBlank { gate.metric }
            need(gate.metric in QaMetric.ALL, "gate '$id' names an unknown metric")
            need(gate.limit.isFinite(), "gate '$id' needs a finite limit")
            need(ids.add(id), "duplicate gate id '$id'")
            if (!config.goldenSet.enabled) {
                need(gate.metric != QaMetric.GOLDEN_SET_PASS_RATE, "gate '$id' needs golden_set.enabled")
            }
            if (config.workload.mode == QaMeasurementMode.SINGLE_PASS) {
                need(gate.metric !in QaMetric.STREAMING_ONLY, "gate '$id' needs workload.mode = autoregressive")
            }
            if (gate.metric in QaMetric.PERCENTILE_METRICS) {
                need(
                    config.measuredIterations >= MIN_ITERATIONS_FOR_PERCENTILES,
                    "gate '$id' needs measured_iterations of at least $MIN_ITERATIONS_FOR_PERCENTILES",
                )
            }
        }
        return config
    }

    private fun need(condition: Boolean, message: String) {
        if (!condition) throw QaConfigException(message)
    }
}

object GoldenSetLoader {
    fun load(context: Context, source: String): List<GoldenVector> {
        val file = try {
            QaJson.decode<GoldenSetFile>(QaConfigLoader.readText(context, source))
        } catch (e: SerializationException) {
            throw QaConfigException("the golden vector file is not valid JSON for this schema: ${e.message}")
        }
        if (file.schema != QaSchema.GOLDEN_SET) {
            throw QaConfigException("unexpected golden schema, expected ${QaSchema.GOLDEN_SET}")
        }
        val ids = mutableSetOf<String>()
        for (vector in file.vectors) {
            if (vector.id.isBlank()) throw QaConfigException("a golden vector has no id")
            if (!ids.add(vector.id)) throw QaConfigException("duplicate golden vector id")
            if (vector.prompt.isBlank()) throw QaConfigException("a golden vector has no prompt")
            if (vector.expected.isBlank()) throw QaConfigException("a golden vector has no expected output")
        }
        return file.vectors
    }
}
