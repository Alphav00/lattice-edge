package dev.lattice.edge.harness

import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Pure-Kotlin benchmark harness models and calculators shared between the JVM core module
 * and the Android `dev.lattice.edge.harness` package. Zero ADB, zero shell exec, zero network.
 */
enum class ThermalLevel(val androidStatus: Int) {
    NONE(0),
    LIGHT(1),
    MODERATE(2),
    SEVERE(3),
    CRITICAL(4),
    EMERGENCY(5),
    SHUTDOWN(6),
    ;

    companion object {
        fun fromAndroidStatus(status: Int): ThermalLevel =
            entries.firstOrNull { it.androidStatus == status }
                ?: if (status < 0) NONE else SHUTDOWN
    }
}

data class ThermalTransition(
    val from: ThermalLevel,
    val to: ThermalLevel,
    val timestampMs: Long,
)

data class ThermalSummary(
    val initial: ThermalLevel,
    val current: ThermalLevel,
    val peak: ThermalLevel,
    val transitionCount: Int,
    val transitions: List<ThermalTransition>,
)

/**
 * Tracks thermal status transitions in-process from `PowerManager.OnThermalStatusChangedListener`.
 */
class ThermalTransitionTracker(
    initialLevel: ThermalLevel = ThermalLevel.NONE,
    private val maxRecordedTransitions: Int = 256,
) {
    private val recorded = ArrayDeque<ThermalTransition>()
    private var initialLevel: ThermalLevel = initialLevel
    private var currentLevel: ThermalLevel = initialLevel
    private var peakLevel: ThermalLevel = initialLevel
    private var totalTransitions: Int = 0

    @Synchronized
    fun record(level: ThermalLevel, timestampMs: Long): ThermalTransition? {
        if (level == currentLevel) return null
        val transition = ThermalTransition(
            from = currentLevel,
            to = level,
            timestampMs = timestampMs,
        )
        currentLevel = level
        if (level.androidStatus > peakLevel.androidStatus) {
            peakLevel = level
        }
        totalTransitions += 1
        if (recorded.size >= maxRecordedTransitions) {
            recorded.removeFirst()
        }
        recorded.addLast(transition)
        return transition
    }

    @Synchronized
    fun recordAndroidStatus(status: Int, timestampMs: Long): ThermalTransition? =
        record(ThermalLevel.fromAndroidStatus(status), timestampMs)

    @Synchronized
    fun summary(initial: ThermalLevel = this.initialLevel): ThermalSummary = ThermalSummary(
        initial = initial,
        current = currentLevel,
        peak = peakLevel,
        transitionCount = totalTransitions,
        transitions = recorded.toList(),
    )

    @Synchronized
    fun reset(initialLevel: ThermalLevel = ThermalLevel.NONE) {
        recorded.clear()
        this.initialLevel = initialLevel
        currentLevel = initialLevel
        peakLevel = initialLevel
        totalTransitions = 0
    }
}

data class FrameMetricsSnapshot(
    val sampleCount: Int,
    val droppedFrames: Int,
    val budgetUs: Long,
    val p50Us: Long,
    val p95Us: Long,
    val p99Us: Long,
    val maxUs: Long,
    val meanUs: Double,
    val vsyncJitterUs: Double,
    val within60FpsBudget: Boolean,
    val totalFramesObserved: Long = sampleCount.toLong(),
    val vsyncOverrunFrames: Int = droppedFrames,
    val trueDroppedFrames: Int = 0,
)

/**
 * Bounded circular buffer computing microsecond 60fps frame durations, vsync jitter,
 * and dropped frame counts with primitive `LongArray` storage to avoid boxed allocations.
 */
class FrameMetricsAggregator(
    val capacity: Int = 4096,
    val budgetUs: Long = DEFAULT_60FPS_BUDGET_US,
    val trueDropThresholdUs: Long = DEFAULT_TRUE_DROP_THRESHOLD_US,
) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
        require(budgetUs > 0L) { "budgetUs must be > 0" }
        require(trueDropThresholdUs >= budgetUs) { "trueDropThresholdUs must be >= budgetUs" }
    }

    private val samplesUs = LongArray(capacity)
    private var writeIndex = 0
    private var count = 0
    private var totalObserved = 0L
    private var vsyncOverrunCount = 0
    private var trueDroppedCount = 0

    @Synchronized
    fun recordDurationNs(durationNs: Long) {
        val us = (durationNs / 1_000L).coerceAtLeast(0L)
        recordDurationUs(us)
    }

    @Synchronized
    fun recordDurationUs(durationUs: Long) {
        val cleanUs = durationUs.coerceAtLeast(0L)
        samplesUs[writeIndex] = cleanUs
        writeIndex = (writeIndex + 1) % capacity
        if (count < capacity) {
            count += 1
        }
        totalObserved += 1L
        if (cleanUs > budgetUs) {
            vsyncOverrunCount += 1
        }
        if (cleanUs > trueDropThresholdUs) {
            trueDroppedCount += 1
        }
    }

    @Synchronized
    fun snapshot(): FrameMetricsSnapshot {
        if (count == 0) {
            return FrameMetricsSnapshot(
                sampleCount = 0,
                droppedFrames = 0,
                budgetUs = budgetUs,
                p50Us = 0L,
                p95Us = 0L,
                p99Us = 0L,
                maxUs = 0L,
                meanUs = 0.0,
                vsyncJitterUs = 0.0,
                within60FpsBudget = true,
                totalFramesObserved = 0L,
                vsyncOverrunFrames = 0,
                trueDroppedFrames = 0,
            )
        }
        val copy = LongArray(count)
        if (count < capacity) {
            samplesUs.copyInto(copy, destinationOffset = 0, startIndex = 0, endIndex = count)
        } else {
            val tail = capacity - writeIndex
            samplesUs.copyInto(copy, destinationOffset = 0, startIndex = writeIndex, endIndex = capacity)
            samplesUs.copyInto(copy, destinationOffset = tail, startIndex = 0, endIndex = writeIndex)
        }
        copy.sort()

        var sum = 0.0
        for (v in copy) sum += v.toDouble()
        val mean = sum / count.toDouble()

        var sqErr = 0.0
        for (v in copy) {
            val diff = v.toDouble() - mean
            sqErr += diff * diff
        }
        val jitter = sqrt(sqErr / count.toDouble())
        val p99 = percentile(copy, 0.99)

        return FrameMetricsSnapshot(
            sampleCount = count,
            droppedFrames = vsyncOverrunCount,
            budgetUs = budgetUs,
            p50Us = percentile(copy, 0.50),
            p95Us = percentile(copy, 0.95),
            p99Us = p99,
            maxUs = copy[count - 1],
            meanUs = mean,
            vsyncJitterUs = jitter,
            within60FpsBudget = p99 <= budgetUs,
            totalFramesObserved = totalObserved,
            vsyncOverrunFrames = vsyncOverrunCount,
            trueDroppedFrames = trueDroppedCount,
        )
    }

    @Synchronized
    fun reset() {
        writeIndex = 0
        count = 0
        totalObserved = 0L
        vsyncOverrunCount = 0
        trueDroppedCount = 0
    }

    private fun percentile(sorted: LongArray, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    companion object {
        /** 16.667 ms expressed in microseconds for a 60 Hz display budget. */
        const val DEFAULT_60FPS_BUDGET_US: Long = 16_667L
        /** 33.334 ms (2 VSync intervals) expressed in microseconds for true dropped frames. */
        const val DEFAULT_TRUE_DROP_THRESHOLD_US: Long = 33_334L
    }
}

enum class BenchmarkStage(val index: Int, val label: String) {
    IDLE(0, "Idle"),
    STAGE_1_THERMAL_BASELINE(1, "Thermal Baseline"),
    STAGE_2_FRAME_METRICS(2, "Frame Metrics Capture"),
    STAGE_3_LITERT_SOAK(3, "LiteRT-LM 15m Soak"),
    STAGE_4_RECEIPT_SIGN(4, "Receipt Signing"),
    COMPLETE(4, "Complete"),
}

data class SoakRunResult(
    val mode: String,
    val elapsedMs: Long,
    val iterations: Long,
    val throughputLabel: String,
    val throughputValue: Double,
    val abortedForThermal: Boolean,
)

/**
 * Pure-Kotlin SHA-256 helper returning strictly lowercase 64-hex digests.
 */
object HarnessDigest {
    private val HEX_40 = Regex("^[a-f0-9]{40}$")
    private val HEX_64 = Regex("^[a-f0-9]{64}$")

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            out.append("0123456789abcdef"[v ushr 4])
            out.append("0123456789abcdef"[v and 0x0f])
        }
        return out.toString()
    }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    fun requireCommitSha40(sha: String): String {
        val clean = sha.lowercase()
        require(HEX_40.matches(clean)) { "commit_sha must be 40 lowercase hex chars" }
        return clean
    }

    fun requireTraceSha64(sha: String): String {
        val clean = sha.lowercase()
        require(HEX_64.matches(clean)) { "parent_trace_sha256 must be 64 lowercase hex chars" }
        return clean
    }
}
