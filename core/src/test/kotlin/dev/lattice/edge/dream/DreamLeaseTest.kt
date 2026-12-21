package dev.lattice.edge.dream

import dev.lattice.edge.model.EngineId
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DreamLeaseTest {
    private var now = 100_000_000L
    private val lease = DreamLease(clock = { now })

    @Test fun a_fresh_process_may_dream() {
        assertNull(lease.tryAcquire(Job(), EngineId.GEMMA))
    }

    @Test fun no_dream_while_a_chat_turn_streams() {
        lease.chatStarted()
        assertEquals(DreamRefusal.CHAT_STREAMING, lease.tryAcquire(Job(), EngineId.GEMMA))
    }

    @Test fun no_dream_within_ten_minutes_of_the_last_chat_turn() {
        lease.chatStarted()
        lease.chatEnded()
        now += DreamLease.QUIET_MILLIS - 1
        assertEquals(DreamRefusal.RECENT_CHAT, lease.tryAcquire(Job(), EngineId.GGUF))
        now += 1
        assertNull(lease.tryAcquire(Job(), EngineId.GGUF))
    }

    @Test fun only_one_dream_at_a_time() {
        val first = Job()
        assertNull(lease.tryAcquire(first, EngineId.GEMMA))
        assertEquals(DreamRefusal.ALREADY_RUNNING, lease.tryAcquire(Job(), EngineId.GEMMA))
        lease.release(first)
        assertNull(lease.tryAcquire(Job(), EngineId.GEMMA))
    }

    @Test fun a_chat_turn_cancels_a_dream_on_gemma() {
        val job = Job()
        assertNull(lease.tryAcquire(job, EngineId.GEMMA))
        lease.chatStarted()
        assertTrue(job.isCancelled)
        assertTrue(lease.wasPreempted(job))
    }

    @Test fun a_chat_turn_leaves_a_dream_on_another_engine_running() {
        val job = Job()
        assertNull(lease.tryAcquire(job, EngineId.GGUF))
        lease.chatStarted()
        assertFalse(job.isCancelled)
        assertFalse(lease.wasPreempted(job))
    }

    @Test fun chat_ended_never_goes_below_zero() {
        lease.chatEnded()
        lease.chatEnded()
        assertFalse(lease.chatStreaming)
        lease.chatStarted()
        assertTrue(lease.chatStreaming)
    }
}
