package dev.lattice.edge.selftest

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Outcome status for one programmatic debug self-test check. */
enum class DebugSelfTestStatus {
    PASS,
    FAIL,
    SKIP,
}

/** Lightweight metadata for an optional screenshot/snapshot captured during a check. */
data class DebugSelfTestSnapshot(
    val label: String,
    val byteCount: Int,
    val mimeType: String = "image/png",
    val filePath: String? = null,
)

/** Result returned by a check's [DebugSelfTestCase.run] block before timing and snapshot metadata are attached. */
data class DebugSelfTestOutcome(
    val status: DebugSelfTestStatus,
    val evidence: String,
)

/** Immutable execution record for one self-test check, serialized into the copyable receipt. */
data class DebugSelfTestResult(
    val id: String,
    val prRef: String,
    val area: String,
    val title: String,
    val status: DebugSelfTestStatus,
    val elapsedMs: Long,
    val evidence: String,
    val snapshot: DebugSelfTestSnapshot? = null,
)

/**
 * Debug-only contract for a verifiable on-device check wired into the in-app Self-Tester.
 * Future PRs register one or more cases so reviewers can tap "Run All" and copy a single receipt.
 */
data class DebugSelfTestCase(
    val id: String,
    val prRef: String,
    val area: String,
    val title: String,
    val run: suspend () -> DebugSelfTestOutcome,
    val captureSnapshot: (suspend () -> DebugSelfTestSnapshot?)? = null,
) {
    init {
        require(id.isNotBlank()) { "Self-test id must not be blank." }
        require(prRef.isNotBlank()) { "Self-test prRef must not be blank." }
        require(area.isNotBlank()) { "Self-test area must not be blank." }
        require(title.isNotBlank()) { "Self-test title must not be blank." }
    }
}

/**
 * Default per-case budget handed to `withTimeoutOrNull` by [DebugSelfTestRegistry].
 *
 * Cooperative cancellation only (#458 F4): the timeout cancels the case coroutine at its next
 * suspension point. A case blocked in a non-cancellable or blocking native call keeps running and
 * can hold the registry past this limit, so this is a soft budget, not a hard wall-clock bound.
 */
const val DEFAULT_CASE_TIMEOUT_MS: Long = 30_000L

/**
 * Deterministic registry and sequential runner for [DebugSelfTestCase] entries.
 * Pure Kotlin (no Android framework references) so it runs identically on JVM tests and on-device.
 *
 * Each case runs inside `withTimeoutOrNull(perCaseTimeoutMs)`. Expiry is recorded as FAIL, but the
 * timeout is cooperative only and cannot interrupt a blocking, non-cancellable case.
 */
class DebugSelfTestRegistry(
    private val clockNanos: () -> Long = { System.nanoTime() },
    private val perCaseTimeoutMs: Long = DEFAULT_CASE_TIMEOUT_MS,
) {
    private val registered = LinkedHashMap<String, DebugSelfTestCase>()

    /** Registers [testCase]. Fails fast if a duplicate deterministic [DebugSelfTestCase.id] is added. */
    fun register(testCase: DebugSelfTestCase): DebugSelfTestRegistry {
        require(testCase.id !in registered) {
            "Duplicate debug self-test id: ${testCase.id}"
        }
        registered[testCase.id] = testCase
        return this
    }

    /** Returns registered checks sorted deterministically by [DebugSelfTestCase.id]. */
    fun cases(): List<DebugSelfTestCase> = registered.values.sortedBy { it.id }

    /**
     * Runs every registered check sequentially in deterministic id order.
     * Non-cancellation exceptions are contained and recorded as [DebugSelfTestStatus.FAIL]
     * so one throwing check never crashes the tester. A case that blocks non-cooperatively is not
     * interrupted by the timeout and can still hold the registry past [perCaseTimeoutMs].
     */
    suspend fun runAll(
        onProgress: (DebugSelfTestResult) -> Unit = {},
    ): List<DebugSelfTestResult> {
        val results = mutableListOf<DebugSelfTestResult>()
        for (testCase in cases()) {
            val result = runOne(testCase)
            results += result
            onProgress(result)
        }
        return results
    }

    private suspend fun runOne(testCase: DebugSelfTestCase): DebugSelfTestResult {
        val startedNanos = clockNanos()
        var snapshot: DebugSelfTestSnapshot? = null
        val outcome = try {
            // Cooperative only: cancels at the next suspension point; a blocking native call is not interrupted.
            withTimeoutOrNull(perCaseTimeoutMs) {
                val base = testCase.run()
                var evidence = base.evidence
                if (testCase.captureSnapshot != null && base.status != DebugSelfTestStatus.SKIP) {
                    try {
                        snapshot = testCase.captureSnapshot.invoke()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        val snapErr = "snapshot_error=${e::class.simpleName ?: "Exception"}"
                        evidence = if (evidence.isBlank()) snapErr else "$evidence; $snapErr"
                    }
                }
                DebugSelfTestOutcome(base.status, evidence)
            } ?: DebugSelfTestOutcome(
                status = DebugSelfTestStatus.FAIL,
                evidence = "timeout after ${perCaseTimeoutMs}ms",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            DebugSelfTestOutcome(
                status = DebugSelfTestStatus.FAIL,
                evidence = "Exception: ${e::class.simpleName ?: "Exception"}",
            )
        }
        val elapsedMs = ((clockNanos() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
        return DebugSelfTestResult(
            id = testCase.id,
            prRef = testCase.prRef,
            area = testCase.area,
            title = testCase.title,
            status = outcome.status,
            elapsedMs = elapsedMs,
            evidence = outcome.evidence,
            snapshot = snapshot,
        )
    }
}

/** Deterministic pure-Kotlin receipt formatter producing structured JSON for clipboard sharing. */
object DebugSelfTestReceiptFormatter {
    const val SCHEMA = "lattice-edge/debug-selftest-receipt@1"

    fun summaryLine(results: List<DebugSelfTestResult>): String {
        val pass = results.count { it.status == DebugSelfTestStatus.PASS }
        val fail = results.count { it.status == DebugSelfTestStatus.FAIL }
        val skip = results.count { it.status == DebugSelfTestStatus.SKIP }
        val totalMs = results.sumOf { it.elapsedMs }
        return "${results.size} checks: $pass PASS, $fail FAIL, $skip SKIP (${totalMs}ms)"
    }

    fun toJson(
        results: List<DebugSelfTestResult>,
        appVersion: String = "unknown",
        buildLabel: String = "debug",
        applicationId: String = "dev.lattice.edge",
    ): String {
        val pass = results.count { it.status == DebugSelfTestStatus.PASS }
        val fail = results.count { it.status == DebugSelfTestStatus.FAIL }
        val skip = results.count { it.status == DebugSelfTestStatus.SKIP }
        val totalMs = results.sumOf { it.elapsedMs }
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"schema\": ").append(q(SCHEMA)).append(",\n")
        sb.append("  \"applicationId\": ").append(q(applicationId)).append(",\n")
        sb.append("  \"appVersion\": ").append(q(appVersion)).append(",\n")
        sb.append("  \"buildLabel\": ").append(q(buildLabel)).append(",\n")
        sb.append("  \"summary\": {\n")
        sb.append("    \"total\": ").append(results.size).append(",\n")
        sb.append("    \"pass\": ").append(pass).append(",\n")
        sb.append("    \"fail\": ").append(fail).append(",\n")
        sb.append("    \"skip\": ").append(skip).append(",\n")
        sb.append("    \"elapsedMs\": ").append(totalMs).append('\n')
        sb.append("  },\n")
        sb.append("  \"results\": [")
        if (results.isNotEmpty()) sb.append('\n')
        results.forEachIndexed { index, r ->
            sb.append("    {\n")
            sb.append("      \"id\": ").append(q(r.id)).append(",\n")
            sb.append("      \"prRef\": ").append(q(r.prRef)).append(",\n")
            sb.append("      \"area\": ").append(q(r.area)).append(",\n")
            sb.append("      \"title\": ").append(q(r.title)).append(",\n")
            sb.append("      \"status\": ").append(q(r.status.name)).append(",\n")
            sb.append("      \"elapsedMs\": ").append(r.elapsedMs).append(",\n")
            sb.append("      \"evidence\": ").append(q(r.evidence))
            if (r.snapshot != null) {
                val snap = r.snapshot
                sb.append(",\n")
                sb.append("      \"snapshot\": {\n")
                sb.append("        \"label\": ").append(q(snap.label)).append(",\n")
                sb.append("        \"byteCount\": ").append(snap.byteCount).append(",\n")
                sb.append("        \"mimeType\": ").append(q(snap.mimeType))
                if (snap.filePath != null) {
                    sb.append(",\n")
                    sb.append("        \"filePath\": ").append(q(snap.filePath)).append('\n')
                } else {
                    sb.append('\n')
                }
                sb.append("      }\n")
            } else {
                sb.append('\n')
            }
            sb.append("    }")
            if (index < results.lastIndex) sb.append(',')
            sb.append('\n')
        }
        sb.append("  ]\n")
        sb.append("}")
        return sb.toString()
    }

    private fun q(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
