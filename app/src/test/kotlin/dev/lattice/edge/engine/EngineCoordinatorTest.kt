package dev.lattice.edge.engine

import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import kotlinx.coroutines.test.runTest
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

        coord.onChoiceChanged(ModelChoice.Remote("qwen3:32b"))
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
}

