package dev.lattice.edge.engine

import dev.lattice.edge.model.EngineId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** #145: admission before a cold load, idle unload, and the background shed. */
class EngineCoordinatorMemoryTest {
    private class Rig(var refusal: String? = null) {
        var clock = 0L
        val loadedNow = mutableSetOf<EngineId>()
        val released = mutableListOf<EngineId>()
        var admitCalls = 0
        val coord = EngineCoordinator(
            releaseGemma = { released += EngineId.GEMMA; loadedNow -= EngineId.GEMMA },
            releaseGguf = { released += EngineId.GGUF; loadedNow -= EngineId.GGUF },
            validateGemma = { null },
            validateGguf = { null },
            isLoaded = { it in loadedNow },
            admit = { admitCalls++; refusal },
            now = { clock },
        )
        /** A turn on [id]: prepareFor, then the engine holds its model. */
        suspend fun turn(id: EngineId) { coord.prepareFor(id); loadedNow += id }
    }

    @Test fun a_cold_load_that_memory_cannot_take_fails_fast_with_the_message() = runTest {
        val rig = Rig(refusal = "Not enough free memory")
        try {
            rig.coord.prepareFor(EngineId.GEMMA)
            fail("expected a refusal")
        } catch (e: IllegalStateException) {
            assertEquals("Not enough free memory", e.message)
        }
    }

    @Test fun a_loaded_engine_is_not_checked_again_on_the_next_turn() = runTest {
        val rig = Rig()
        rig.turn(EngineId.GEMMA)
        rig.turn(EngineId.GEMMA)
        rig.turn(EngineId.GEMMA)
        assertEquals(1, rig.admitCalls)
    }

    @Test fun the_check_runs_after_the_other_engine_is_released() = runTest {
        val rig = Rig()
        rig.turn(EngineId.GEMMA)
        var releasedBeforeCheck = false
        val coord = EngineCoordinator(
            releaseGemma = { rig.loadedNow -= EngineId.GEMMA },
            releaseGguf = {},
            validateGemma = { null }, validateGguf = { null },
            isLoaded = { it in rig.loadedNow },
            admit = { releasedBeforeCheck = EngineId.GEMMA !in rig.loadedNow; null },
        )
        coord.prepareFor(EngineId.GEMMA)
        coord.prepareFor(EngineId.GGUF)
        assertTrue(releasedBeforeCheck)
    }

    @Test fun an_engine_idle_for_ten_minutes_is_unloaded_and_reloads_on_the_next_ask() = runTest {
        val rig = Rig()
        rig.turn(EngineId.GGUF)
        rig.clock = EngineCoordinator.IDLE_UNLOAD_MS - 1
        rig.coord.releaseIdle(EngineCoordinator.IDLE_UNLOAD_MS)
        assertEquals(emptyList<EngineId>(), rig.released)
        rig.clock = EngineCoordinator.IDLE_UNLOAD_MS
        rig.coord.releaseIdle(EngineCoordinator.IDLE_UNLOAD_MS)
        assertEquals(listOf(EngineId.GGUF), rig.released)
        // The next ask is a cold load again, so admission runs again.
        rig.turn(EngineId.GGUF)
        assertEquals(2, rig.admitCalls)
    }

    @Test fun a_recent_turn_keeps_the_engine_loaded() = runTest {
        val rig = Rig()
        rig.turn(EngineId.GEMMA)
        rig.clock = 9 * 60_000L
        rig.turn(EngineId.GEMMA)
        rig.clock = 15 * 60_000L
        rig.coord.releaseIdle(EngineCoordinator.IDLE_UNLOAD_MS)
        assertEquals(emptyList<EngineId>(), rig.released)
    }

    @Test fun background_shed_releases_the_last_engine_too() = runTest {
        val rig = Rig()
        rig.turn(EngineId.GEMMA)
        rig.coord.shedExtra()
        assertEquals(emptyList<EngineId>(), rig.released)
        rig.coord.shedAll()
        assertEquals(listOf(EngineId.GEMMA), rig.released)
    }

    @Test fun a_turn_during_an_idle_release_waits_for_it_and_then_passes_admission() = runTest {
        val gate = CompletableDeferred<Unit>()
        val loadedNow = mutableSetOf(EngineId.GEMMA)
        var admitCalls = 0
        var clock = 0L
        val coord = EngineCoordinator(
            releaseGemma = { gate.await(); loadedNow -= EngineId.GEMMA },
            releaseGguf = {},
            validateGemma = { null },
            validateGguf = { null },
            isLoaded = { it in loadedNow },
            admit = { admitCalls++; null },
            now = { clock },
        )
        coord.prepareFor(EngineId.GEMMA) // already holds its model: no admission
        assertEquals(0, admitCalls)
        clock = 15 * 60_000L
        val release = launch { coord.releaseIdle(EngineCoordinator.IDLE_UNLOAD_MS) }
        runCurrent() // the release has taken GEMMA out and waits inside releaseGemma
        var prepared = false
        val turn = launch { coord.prepareFor(EngineId.GEMMA); prepared = true }
        runCurrent()
        assertTrue("the turn must wait for the pending release", !prepared)
        gate.complete(Unit)
        release.join(); turn.join()
        assertTrue(prepared)
        assertEquals("the reload after the release is a cold load and is checked", 1, admitCalls)
    }

    @Test fun a_failed_release_still_lets_the_next_turn_through() = runTest {
        var clock = 0L
        val coord = EngineCoordinator(
            releaseGemma = { error("native release failed") },
            releaseGguf = {},
            validateGemma = { null },
            validateGguf = { null },
            isLoaded = { false },
            now = { clock },
        )
        coord.prepareFor(EngineId.GEMMA)
        clock = 15 * 60_000L
        try { coord.releaseIdle(EngineCoordinator.IDLE_UNLOAD_MS); fail("expected the release error") } catch (_: IllegalStateException) {}
        coord.prepareFor(EngineId.GEMMA) // returns, no waiter left behind
    }

    @Test fun a_model_too_big_for_the_phone_is_refused_before_the_other_engine_is_released() = runTest {
        val rig = Rig()
        rig.turn(EngineId.GEMMA)
        val coord = EngineCoordinator(
            releaseGemma = { rig.released += EngineId.GEMMA; rig.loadedNow -= EngineId.GEMMA },
            releaseGguf = {},
            validateGemma = { null },
            validateGguf = { null },
            isLoaded = { it in rig.loadedNow },
            capacity = { id -> if (id == EngineId.GGUF) "too big" else null },
        )
        coord.prepareFor(EngineId.GEMMA)
        try { coord.prepareFor(EngineId.GGUF); fail("expected a refusal") } catch (e: IllegalStateException) {
            assertEquals("too big", e.message)
        }
        assertEquals(emptyList<EngineId>(), rig.released)
        assertEquals(EngineId.GEMMA, coord.activeHeavy)
    }
}
