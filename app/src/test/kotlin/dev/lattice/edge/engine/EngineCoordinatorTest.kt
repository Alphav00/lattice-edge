package dev.lattice.edge.engine

import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineCoordinatorTest {
    @Test fun switching_between_gemma_and_gguf_releases_previous_engine() = runTest {
        var gemmaReleased = 0
        var ggufReleased = 0
        val coord = EngineCoordinator(
            releaseGemma = { gemmaReleased++ },
            releaseGguf = { ggufReleased++ },
            validateGemma = { null },
            validateGguf = { null },
        )

        coord.onChoiceChanged(ModelChoice.Local(EngineId.GEMMA))
        assertEquals(0, gemmaReleased)
        assertEquals(0, ggufReleased)
        assertNull(coord.localModelError.value)

        coord.onChoiceChanged(ModelChoice.Local(EngineId.GGUF))
        assertEquals(1, gemmaReleased)
        assertEquals(0, ggufReleased)
        assertNull(coord.localModelError.value)

        coord.onChoiceChanged(ModelChoice.Local(EngineId.GEMMA))
        assertEquals(1, gemmaReleased)
        assertEquals(1, ggufReleased)

        coord.onChoiceChanged(ModelChoice.Auto)
        assertEquals(2, gemmaReleased)
        assertEquals(1, ggufReleased)
    }

    /** The engines call prepareFor before each load, so Auto and fallback loads stay exclusive too. */
    @Test fun prepare_for_releases_the_other_heavy_engine_only() = runTest {
        var gemmaReleased = 0
        var ggufReleased = 0
        val coord = EngineCoordinator(
            releaseGemma = { gemmaReleased++ },
            releaseGguf = { ggufReleased++ },
            validateGemma = { null },
            validateGguf = { null },
        )
        coord.onChoiceChanged(ModelChoice.Auto)

        coord.prepareFor(EngineId.GEMMA)
        coord.prepareFor(EngineId.GEMMA)
        assertEquals(0, gemmaReleased)
        assertEquals(0, ggufReleased)

        coord.prepareFor(EngineId.GGUF)
        assertEquals(1, gemmaReleased)
        assertEquals(0, ggufReleased)

        coord.prepareFor(EngineId.GEMMA)
        assertEquals(1, gemmaReleased)
        assertEquals(1, ggufReleased)
    }

    @Test fun selecting_missing_or_corrupt_local_model_surfaces_error() = runTest {
        val coord = EngineCoordinator(
            releaseGemma = {},
            releaseGguf = {},
            validateGemma = { "Model file not found" },
            validateGguf = { "Invalid .gguf file header (expected GGUF magic bytes)" },
        )

        coord.onChoiceChanged(ModelChoice.Local(EngineId.GEMMA))
        assertEquals("Model file not found", coord.localModelError.value)

        coord.onChoiceChanged(ModelChoice.Local(EngineId.GGUF))
        assertEquals("Invalid .gguf file header (expected GGUF magic bytes)", coord.localModelError.value)

        coord.onChoiceChanged(ModelChoice.Local(EngineId.NANO))
        assertNull(coord.localModelError.value)
    }

    /** PR 264 M1: a model switch under Auto writes the path; that must not unload the model it just loaded. */
    @Test fun a_path_change_alone_releases_nothing_and_rechecks_the_model() = runTest {
        var gemmaReleased = 0
        var gemmaError: String? = null
        val coord = EngineCoordinator(
            releaseGemma = { gemmaReleased++ },
            releaseGguf = {},
            validateGemma = { gemmaError },
            validateGguf = { null },
        )
        coord.onChoiceChanged(ModelChoice.Auto)
        coord.prepareFor(EngineId.GEMMA)
        coord.onPathChanged(ModelChoice.Auto)
        assertEquals(0, gemmaReleased)

        coord.onChoiceChanged(ModelChoice.Local(EngineId.GEMMA))
        gemmaError = "Model file not found"
        coord.onPathChanged(ModelChoice.Local(EngineId.GEMMA))
        assertEquals(0, gemmaReleased)
        assertEquals("Model file not found", coord.localModelError.value)
    }

    @Test fun both_engines_stay_loaded_when_they_fit_and_pressure_sheds_the_older_one() = runTest {
        var gemmaReleased = 0
        var ggufReleased = 0
        val notes = mutableListOf<String>()
        val coord = EngineCoordinator(
            releaseGemma = { gemmaReleased++ },
            releaseGguf = { ggufReleased++ },
            validateGemma = { null },
            validateGguf = { null },
            fitsAlongside = { true },
            note = { notes += it },
        )
        coord.onChoiceChanged(ModelChoice.Auto)
        coord.prepareFor(EngineId.GEMMA)
        coord.prepareFor(EngineId.GGUF)
        coord.prepareFor(EngineId.GEMMA)
        assertEquals(0, gemmaReleased)
        assertEquals(0, ggufReleased)
        assertEquals(EngineId.GEMMA, coord.activeHeavy)
        assertEquals(1, notes.count { it.startsWith("memory:") })

        coord.shedExtra()
        assertEquals(0, gemmaReleased)
        assertEquals(1, ggufReleased)
        // After shedding, a GGUF load that fits keeps Gemma again.
        coord.prepareFor(EngineId.GGUF)
        assertEquals(0, gemmaReleased)
    }

    @Test fun a_failing_budget_check_falls_back_to_one_at_a_time() = runTest {
        var gemmaReleased = 0
        val coord = EngineCoordinator(
            releaseGemma = { gemmaReleased++ },
            releaseGguf = {},
            validateGemma = { null },
            validateGguf = { null },
            fitsAlongside = { error("no memory info") },
        )
        coord.prepareFor(EngineId.GEMMA)
        coord.prepareFor(EngineId.GGUF)
        assertEquals(1, gemmaReleased)
    }

    @Test fun a_choice_change_frees_both_side_by_side_engines_but_the_target() = runTest {
        var gemmaReleased = 0
        var ggufReleased = 0
        val coord = EngineCoordinator(
            releaseGemma = { gemmaReleased++ },
            releaseGguf = { ggufReleased++ },
            validateGemma = { null },
            validateGguf = { null },
            fitsAlongside = { true },
        )
        coord.onChoiceChanged(ModelChoice.Auto)
        coord.prepareFor(EngineId.GEMMA)
        coord.prepareFor(EngineId.GGUF)
        coord.onChoiceChanged(ModelChoice.Local(EngineId.NANO))
        assertEquals(1, gemmaReleased)
        assertEquals(1, ggufReleased)
    }

    /** The budget check counts the file being loaded; an engine already resident must not be asked again. */
    @Test fun a_resident_engine_keeps_its_neighbour_even_when_the_check_would_now_fail() = runTest {
        var ggufReleased = 0
        var fits = true
        val coord = EngineCoordinator(
            releaseGemma = {}, releaseGguf = { ggufReleased++ }, validateGemma = { null }, validateGguf = { null },
            fitsAlongside = { fits },
        )
        coord.onChoiceChanged(ModelChoice.Auto)
        coord.prepareFor(EngineId.GGUF)
        coord.prepareFor(EngineId.GEMMA) // fits: both loaded
        fits = false                       // its own file now counts as used memory
        coord.prepareFor(EngineId.GEMMA)
        coord.prepareFor(EngineId.GEMMA)
        assertEquals(0, ggufReleased)
    }

    @Test fun picking_the_active_engine_still_frees_the_one_beside_it() = runTest {
        var ggufReleased = 0
        var gemmaReleased = 0
        val coord = EngineCoordinator(
            releaseGemma = { gemmaReleased++ }, releaseGguf = { ggufReleased++ }, validateGemma = { null }, validateGguf = { null },
            fitsAlongside = { true },
        )
        coord.onChoiceChanged(ModelChoice.Auto)
        coord.prepareFor(EngineId.GGUF)
        coord.prepareFor(EngineId.GEMMA) // Gemma active, GGUF beside it
        coord.onChoiceChanged(ModelChoice.Local(EngineId.GEMMA))
        assertEquals(1, ggufReleased)
        assertEquals(0, gemmaReleased)
    }

    /** An engine that released itself (a model switch, dreaming) is not resident any more: check again. */
    @Test fun a_self_released_engine_is_checked_again_on_reload() = runTest {
        var ggufReleased = 0
        var gemmaLoaded = true
        var fits = true
        val coord = EngineCoordinator(
            releaseGemma = {}, releaseGguf = { ggufReleased++ }, validateGemma = { null }, validateGguf = { null },
            fitsAlongside = { fits }, isLoaded = { it != EngineId.GEMMA || gemmaLoaded },
        )
        coord.onChoiceChanged(ModelChoice.Auto)
        coord.prepareFor(EngineId.GGUF)
        coord.prepareFor(EngineId.GEMMA) // fits: both loaded
        assertEquals(0, ggufReleased)
        gemmaLoaded = false              // Gemma released itself (model switch)
        fits = false                     // and memory is tighter now
        coord.prepareFor(EngineId.GEMMA) // not resident: the check runs and GGUF goes
        assertEquals(1, ggufReleased)
    }

    @Test fun shedding_does_not_hold_the_lock_while_a_release_runs() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val coord = EngineCoordinator(
            releaseGemma = {}, releaseGguf = { gate.await() }, validateGemma = { null }, validateGguf = { null },
            fitsAlongside = { true },
        )
        coord.onChoiceChanged(ModelChoice.Auto)
        coord.prepareFor(EngineId.GGUF)
        coord.prepareFor(EngineId.GEMMA)
        val shed = launch { coord.shedExtra() }
        yield()
        coord.prepareFor(EngineId.GEMMA) // must not wait for the slow GGUF release
        gate.complete(Unit)
        shed.join()
    }

    /** A cold load the Router stopped waiting for is not "released": it may finish later and must stay sheddable. */
    @Test fun an_engine_still_loading_stays_tracked_and_is_shed_later() = runTest {
        var gemmaReleased = 0
        val coord = EngineCoordinator(
            releaseGemma = { gemmaReleased++ }, releaseGguf = {}, validateGemma = { null }, validateGguf = { null },
            fitsAlongside = { true }, isLoaded = { false }, // nothing reports loaded yet
        )
        coord.onChoiceChanged(ModelChoice.Auto)
        coord.prepareFor(EngineId.GEMMA) // cold load starts, the wait expires
        coord.prepareFor(EngineId.GGUF)  // fallback prepares: Gemma must not be forgotten
        coord.shedExtra()
        assertEquals(1, gemmaReleased)
    }
}
