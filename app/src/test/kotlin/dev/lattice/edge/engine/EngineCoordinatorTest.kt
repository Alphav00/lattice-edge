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

    /** A new active .litertlm path re-runs validation, so a bad file shows up as soon as it is picked. */
    @Test fun litertlm_model_swap_revalidates_the_active_file() = runTest {
        var error: String? = null
        val coord = EngineCoordinator(
            releaseGemma = {},
            releaseGguf = {},
            validateGemma = { error },
            validateGguf = { null },
        )
        coord.onChoiceChanged(ModelChoice.Local(EngineId.GEMMA))
        assertNull(coord.localModelError.value)

        error = "Invalid .litertlm file header (corrupt or unsupported format)"
        coord.onChoiceChanged(ModelChoice.Local(EngineId.GEMMA))
        assertEquals(error, coord.localModelError.value)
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
}
