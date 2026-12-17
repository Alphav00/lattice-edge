package dev.lattice.edge.engine

import dev.lattice.edge.model.EngineId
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
}
