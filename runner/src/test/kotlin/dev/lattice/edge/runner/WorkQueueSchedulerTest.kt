package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkQueueSchedulerTest {
    private var now = 1_000L
    private fun scheduler(maxConcurrent: Int = 2) = WorkQueueScheduler(maxConcurrent = maxConcurrent) { now += 10; now }

    @Test fun enforces_wip_cap_and_critical_path_ordering() {
        val q = scheduler(maxConcurrent = 2)
        q.enqueue("bg-1", "Background cleanup", Lane.BACKGROUND_OPS, priority = 10)
        q.enqueue("crit-1", "Merge critical fix", Lane.CRITICAL_PATH, priority = 1)
        q.enqueue("pr-1", "Review active PR", Lane.ACTIVE_PR, priority = 5)
        q.enqueue("crit-2", "Fix CI break", Lane.CRITICAL_PATH, priority = 9)

        val batch = q.nextDispatchable()
        assertEquals(listOf("crit-2", "crit-1"), batch.map { it.id })

        q.markInFlight("crit-2")
        assertEquals(listOf("crit-1"), q.nextDispatchable().map { it.id })

        q.markInFlight("crit-1")
        assertTrue(q.nextDispatchable().isEmpty())
    }

    @Test fun starves_noise_while_critical_or_active_work_exists() {
        val q = scheduler(maxConcurrent = 2)
        q.enqueue("noise-1", "Status ping", Lane.NOISE, priority = 100)
        q.enqueue("pr-1", "Active PR review", Lane.ACTIVE_PR, priority = 1)

        assertEquals(listOf("pr-1"), q.nextDispatchable().map { it.id })

        q.markInFlight("pr-1")
        assertTrue(q.nextDispatchable().isEmpty())

        q.markCompleted("pr-1", "merged")
        assertEquals(listOf("noise-1"), q.nextDispatchable().map { it.id })
    }

    @Test fun coalesces_matching_dedupe_key_and_upgrades_lane() {
        val q = scheduler()
        val first = q.enqueue("n1", "Lint ping", Lane.NOISE, priority = 1, dedupeKey = "ci-lint", reason = "run 1")
        val second = q.enqueue("n2", "Urgent lint ping", Lane.ACTIVE_PR, priority = 5, dedupeKey = "ci-lint", reason = "run 2")

        assertEquals(first.id, second.id)
        assertEquals(Lane.ACTIVE_PR, second.lane)
        assertEquals(5, second.priority)
        assertEquals(1, second.coalescedCount)
        assertEquals("run 2", second.lastReason)
        assertEquals(1, q.rollupDigest().coalescedNoiseCount)
    }

    @Test fun gates_dag_dependencies_until_completed() {
        val q = scheduler(maxConcurrent = 2)
        q.enqueue("pr-478", "Fix RunnerDesk", Lane.ACTIVE_PR, priority = 5)
        q.enqueue("pr-449", "Merge runner flow", Lane.CRITICAL_PATH, priority = 10, dependsOn = setOf("pr-478"))

        assertEquals(listOf("pr-478"), q.nextDispatchable().map { it.id })

        q.markInFlight("pr-478")
        assertTrue(q.nextDispatchable().isEmpty())

        q.markCompleted("pr-478", "sha=49c8cf84")
        assertEquals(listOf("pr-449"), q.nextDispatchable().map { it.id })
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejects_dag_cycle() {
        val q = scheduler()
        q.enqueue("a", "Step A", Lane.ACTIVE_PR, dependsOn = setOf("b"))
        q.enqueue("b", "Step B", Lane.ACTIVE_PR, dependsOn = setOf("a"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejects_self_dependency() {
        scheduler().enqueue("self", "Self loop", Lane.BACKGROUND_OPS, dependsOn = setOf("self"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejects_blank_id_or_title() {
        scheduler().enqueue(" ", "Valid title", Lane.BACKGROUND_OPS)
    }

    @Test fun retry_cap_triggers_eliminated_circuit_breaker() {
        val q = scheduler()
        q.enqueue("flaky", "Flaky task", Lane.BACKGROUND_OPS, maxRetries = 2)
        q.markInFlight("flaky")

        val afterFirst = q.recordFailure("flaky", "timeout 1")
        assertEquals(WorkState.QUEUED, afterFirst.state)
        assertEquals(1, afterFirst.attempts)

        q.markInFlight("flaky")
        val afterSecond = q.recordFailure("flaky", "timeout 2")
        assertEquals(WorkState.ELIMINATED, afterSecond.state)
        assertEquals(2, afterSecond.attempts)
        assertTrue(q.nextDispatchable().isEmpty())
    }

    @Test fun blocking_failure_moves_item_to_blocked_before_elimination() {
        val q = scheduler()
        q.enqueue("op-1", "Needs approval", Lane.ACTIVE_PR, maxRetries = 3)
        q.markInFlight("op-1")
        val blocked = q.recordFailure("op-1", "waiting on gate", blocking = true)
        assertEquals(WorkState.BLOCKED, blocked.state)
        assertEquals(listOf("op-1"), q.rollupDigest().blocked.map { it.id })
    }

    @Test fun format_rollup_returns_concise_single_summary() {
        val q = scheduler(maxConcurrent = 2)
        q.enqueue("pr-478", "RunnerDesk fixes", Lane.CRITICAL_PATH)
        q.enqueue("noise-1", "Ping 1", Lane.NOISE, dedupeKey = "ping")
        q.enqueue("noise-2", "Ping 2", Lane.NOISE, dedupeKey = "ping")
        q.markInFlight("pr-478")

        val text = q.formatRollup()
        assertTrue(text.contains("WORK_QUEUE in_flight=1/2"))
        assertTrue(text.contains("coalesced=1"))
        assertTrue(text.contains("IN_FLIGHT: pr-478(CRITICAL_PATH)"))
        assertFalse(text.contains("noise-2"))
    }
}
