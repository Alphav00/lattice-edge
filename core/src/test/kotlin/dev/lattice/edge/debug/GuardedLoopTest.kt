package dev.lattice.edge.debug

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardedLoopTest {
    @Test
    fun a_failing_pass_is_reported_and_the_loop_goes_on() = runTest {
        val reports = mutableListOf<String>()
        var passes = 0
        val job = launch {
            guardedLoop("idle unload", { reports += it }, retryMs = 1_000) {
                passes++
                if (passes == 2) error("native release failed")
                delay(100)
            }
        }
        advanceTimeBy(5_000); runCurrent()
        job.cancelAndJoin()
        assertEquals(listOf("idle unload failed: IllegalStateException: native release failed"), reports)
        assertTrue("the loop kept running after the failure: $passes passes", passes > 5)
    }

    @Test
    fun cancelling_ends_the_loop_and_is_not_reported() = runTest {
        val reports = mutableListOf<String>()
        val job = launch { guardedLoop("poll", { reports += it }) { delay(1_000) } }
        advanceTimeBy(2_500)
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(emptyList<String>(), reports)
    }

    @Test
    fun a_report_that_throws_does_not_end_the_loop() = runTest {
        var passes = 0
        val job = launch {
            guardedLoop("poll", { throw IllegalStateException("log full") }, retryMs = 10) {
                passes++
                throw IllegalArgumentException("x")
            }
        }
        advanceTimeBy(100); runCurrent()
        job.cancelAndJoin()
        assertTrue(passes > 3)
    }
}
