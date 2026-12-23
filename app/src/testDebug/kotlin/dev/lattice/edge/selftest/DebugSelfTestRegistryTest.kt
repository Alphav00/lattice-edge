package dev.lattice.edge.selftest

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugSelfTestRegistryTest {

    @Test
    fun runAll_aggregatesStatuses_inDeterministicOrder_andContainsExceptions() = runTest {
        var fakeNanos = 0L
        val registry = DebugSelfTestRegistry(clockNanos = { fakeNanos })

        registry.register(
            DebugSelfTestCase(
                id = "z.boom",
                prRef = "PR-999",
                area = "smoke",
                title = "Throws runtime error",
                run = {
                    fakeNanos += 15_000_000L
                    error("kaboom \"quoted\"\nline2")
                },
            ),
        )
        registry.register(
            DebugSelfTestCase(
                id = "a.pass",
                prRef = "PR-100",
                area = "core",
                title = "Passes cleanly",
                run = {
                    fakeNanos += 5_000_000L
                    DebugSelfTestOutcome(DebugSelfTestStatus.PASS, "ok")
                },
                captureSnapshot = {
                    DebugSelfTestSnapshot(label = "a_snap", byteCount = 128)
                },
            ),
        )
        registry.register(
            DebugSelfTestCase(
                id = "m.skip",
                prRef = "PR-101",
                area = "ui",
                title = "Skipped check",
                run = {
                    fakeNanos += 2_000_000L
                    DebugSelfTestOutcome(DebugSelfTestStatus.SKIP, "headless")
                },
                captureSnapshot = {
                    error("must not be called on SKIP")
                },
            ),
        )

        val progressIds = mutableListOf<String>()
        val results = registry.runAll { progressIds += it.id }

        assertEquals(listOf("a.pass", "m.skip", "z.boom"), results.map { it.id })
        assertEquals(listOf("a.pass", "m.skip", "z.boom"), progressIds)
        assertEquals(DebugSelfTestStatus.PASS, results[0].status)
        assertEquals(5L, results[0].elapsedMs)
        assertEquals(128, results[0].snapshot?.byteCount)
        assertEquals(DebugSelfTestStatus.SKIP, results[1].status)
        assertEquals(2L, results[1].elapsedMs)
        assertEquals(DebugSelfTestStatus.FAIL, results[2].status)
        assertEquals(15L, results[2].elapsedMs)
        assertTrue(results[2].evidence.contains("IllegalStateException"))

        assertEquals(
            "3 checks: 1 PASS, 1 FAIL, 1 SKIP (22ms)",
            DebugSelfTestReceiptFormatter.summaryLine(results),
        )

        val json = DebugSelfTestReceiptFormatter.toJson(results, appVersion = "1.0.3 (1)", buildLabel = "standard")
        assertTrue(json.contains("\"schema\": \"lattice-edge/debug-selftest-receipt@1\""))
        assertTrue(json.contains("\"total\": 3"))
        assertTrue(json.contains("\"pass\": 1"))
        assertTrue(json.contains("\"fail\": 1"))
        assertTrue(json.contains("\"skip\": 1"))
        assertTrue(json.contains("\"elapsedMs\": 22"))
        assertFalse(json.contains("kaboom"))
        assertTrue(json.contains("IllegalStateException"))
    }

    @Test
    fun runAll_containsSnapshotHookException_withoutCrashing() = runTest {
        val registry = DebugSelfTestRegistry()
        registry.register(
            DebugSelfTestCase(
                id = "snap.err",
                prRef = "foundation",
                area = "snapshot",
                title = "Snapshot throws",
                run = { DebugSelfTestOutcome(DebugSelfTestStatus.PASS, "base_ok") },
                captureSnapshot = { throw IllegalArgumentException("bad viewport") },
            ),
        )

        val results = registry.runAll()
        assertEquals(1, results.size)
        assertEquals(DebugSelfTestStatus.PASS, results[0].status)
        assertEquals(null, results[0].snapshot)
        assertTrue(results[0].evidence.contains("base_ok"))
        assertTrue(results[0].evidence.contains("snapshot_error=IllegalArgumentException"))
        assertFalse(results[0].evidence.contains("bad viewport"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun register_rejectsDuplicateId() {
        val c = DebugSelfTestCase(
            id = "dup.id",
            prRef = "foundation",
            area = "registry",
            title = "First",
            run = { DebugSelfTestOutcome(DebugSelfTestStatus.PASS, "ok") },
        )
        DebugSelfTestRegistry().register(c).register(c)
    }

    @Test
    fun baselineRunnerGraphValidatorCheck_passes() = runTest {
        val result = DebugSelfTestRegistry()
            .register(DebugSelfTestBaseline.runnerGraphValidatorCheck())
            .runAll()
            .single()
        assertEquals(result.evidence, DebugSelfTestStatus.PASS, result.status)
        assertTrue(result.evidence.contains("valid_problems=0"))
    }

    @Test
    fun runAll_timesOutHangingCase_andContinues() = runTest {
        val registry = DebugSelfTestRegistry(perCaseTimeoutMs = 50L)
        registry.register(
            DebugSelfTestCase(
                id = "a.hang",
                prRef = "fix-453",
                area = "timeout",
                title = "Hangs past per-case timeout",
                run = {
                    delay(5_000L)
                    DebugSelfTestOutcome(DebugSelfTestStatus.PASS, "should_not_finish")
                },
            ),
        )
        registry.register(
            DebugSelfTestCase(
                id = "b.after",
                prRef = "fix-453",
                area = "timeout",
                title = "Runs after timeout",
                run = { DebugSelfTestOutcome(DebugSelfTestStatus.PASS, "recovered") },
            ),
        )

        val results = registry.runAll()
        assertEquals(2, results.size)
        assertEquals(DebugSelfTestStatus.FAIL, results[0].status)
        assertTrue(results[0].evidence.contains("timeout after 50ms"))
        assertEquals(DebugSelfTestStatus.PASS, results[1].status)
        assertEquals("recovered", results[1].evidence)
    }
}
