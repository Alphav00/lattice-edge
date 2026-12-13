@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.lattice.edge.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StallGuardTest {
    private class Outcome(val items: List<Int>, val error: Throwable?)

    private suspend fun TestScope.guarded(upstream: Flow<Int>): Outcome {
        val items = mutableListOf<Int>()
        val error = try {
            upstream.stallGuard(90_000L, 30_000L, 300_000L) { testScheduler.currentTime }.collect { items += it }
            null
        } catch (e: Throwable) {
            e
        }
        return Outcome(items, error)
    }

    @Test fun steady_stream_longer_than_sixty_seconds_passes() = runTest {
        val out = guarded(flow { repeat(10) { delay(10_000L); emit(it) } })
        assertNull(out.error)
        assertEquals((0 until 10).toList(), out.items)
        assertEquals(100_000L, testScheduler.currentTime)
    }

    @Test fun stream_that_never_starts_fails_with_first() = runTest {
        val out = guarded(flow { delay(200_000L); emit(1) })
        val e = out.error as StreamStalledException
        assertEquals(StreamStalledException.Kind.FIRST, e.kind)
        assertEquals(90_000L, e.afterMs)
        assertTrue(out.items.isEmpty())
    }

    @Test fun stream_that_goes_quiet_after_some_items_fails_with_idle() = runTest {
        val out = guarded(flow { delay(10_000L); emit(1); delay(10_000L); emit(2); delay(100_000L); emit(3) })
        val e = out.error as StreamStalledException
        assertEquals(StreamStalledException.Kind.IDLE, e.kind)
        assertEquals(50_000L, e.afterMs)
        assertEquals(listOf(1, 2), out.items)
    }

    @Test fun steady_stream_fails_with_total_at_the_limit() = runTest {
        var n = 0
        val out = guarded(flow { while (true) { delay(7_000L); emit(n++) } })
        val e = out.error as StreamStalledException
        assertEquals(StreamStalledException.Kind.TOTAL, e.kind)
        assertEquals(300_000L, e.afterMs)
        assertEquals(42, out.items.size)
    }

    @Test fun upstream_exception_passes_through() = runTest {
        val out = guarded(flow { emit(1); delay(1_000L); throw IllegalStateException("boom") })
        val e = out.error
        assertNotNull(e)
        assertTrue(e is IllegalStateException)
        assertEquals("boom", e?.message)
    }

    @Test fun normal_completion_passes_through() = runTest {
        val out = guarded(flow { emit(1); emit(2) })
        assertNull(out.error)
        assertEquals(listOf(1, 2), out.items)
    }

    @Test fun upstream_is_cancelled_when_the_guard_throws() = runTest {
        var cancelled = false
        val out = guarded(
            flow {
                try {
                    emit(1)
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            },
        )
        assertTrue(out.error is StreamStalledException)
        assertTrue(cancelled)
    }

    @Test fun collector_cancellation_is_not_a_stall() = runTest {
        var cancelled = false
        var stalled = false
        val job = launch {
            try {
                flow {
                    try {
                        emit(1)
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }.stallGuard(90_000L, 30_000L, 300_000L) { testScheduler.currentTime }.collect { }
            } catch (e: StreamStalledException) {
                stalled = true
            }
        }
        runCurrent()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(stalled)
        assertTrue(cancelled)
    }

    @Test fun stall_exception_is_not_a_cancellation() {
        val e: Throwable = StreamStalledException(StreamStalledException.Kind.IDLE, 1L)
        assertFalse(e is CancellationException)
    }
}
