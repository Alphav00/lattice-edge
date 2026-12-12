package dev.lattice.edge.engine

import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates heavy local model runtimes ([GemmaEngine] and [GgufEngine]) so switching
 * active engines releases the previously loaded model's native memory before initializing the next.
 */
class EngineCoordinator(
    private val releaseGemma: suspend () -> Unit,
    private val releaseGguf: suspend () -> Unit,
    private val validateGemma: suspend () -> String?,
    private val validateGguf: suspend () -> String?,
) {
    constructor(gemma: GemmaEngine, gguf: GgufEngine) : this(
        releaseGemma = { gemma.release() },
        releaseGguf = { gguf.release() },
        validateGemma = { GemmaEngine.validateModelFile(gemma.activeModelFile()) },
        validateGguf = { gguf.validateRuntimeAndModel() },
    )

    private val lock = Mutex()
    @Volatile private var activeHeavyLocal: EngineId? = null

    /** The heavy local engine loaded or picked last (read only; dreaming refuses when it is not Gemma). */
    val activeHeavy: EngineId? get() = activeHeavyLocal

    private val _localModelError = MutableStateFlow<String?>(null)
    val localModelError: StateFlow<String?> = _localModelError.asStateFlow()

    /** Called when [ModelChoice] or the configured GGUF or .litertlm model path changes. */
    suspend fun onChoiceChanged(choice: ModelChoice) = lock.withLock {
        val target = (choice as? ModelChoice.Local)?.engine
        if (activeHeavyLocal != null && activeHeavyLocal != target) {
            when (activeHeavyLocal) {
                EngineId.GEMMA -> releaseGemma()
                EngineId.GGUF -> releaseGguf()
                else -> Unit
            }
        }
        activeHeavyLocal = when (target) {
            EngineId.GEMMA, EngineId.GGUF -> target
            else -> null
        }
        _localModelError.value = when (target) {
            EngineId.GEMMA -> validateGemma()
            EngineId.GGUF -> validateGguf()
            else -> null
        }
    }

    /**
     * Called when only a model path changed and [choice] did not: re-checks the chosen engine's
     * model without releasing anything. A loaded engine reloads the new file on its next use.
     */
    suspend fun onPathChanged(choice: ModelChoice) = lock.withLock {
        _localModelError.value = when ((choice as? ModelChoice.Local)?.engine) {
            EngineId.GEMMA -> validateGemma()
            EngineId.GGUF -> validateGguf()
            else -> null
        }
    }

    /**
     * Releases any other heavy local engine before [engineId] initializes. The engines call this
     * before each load (also under Auto and fallback), never while holding their own locks.
     */
    suspend fun prepareFor(engineId: EngineId) = lock.withLock {
        if (activeHeavyLocal != null && activeHeavyLocal != engineId) {
            when (activeHeavyLocal) {
                EngineId.GEMMA -> releaseGemma()
                EngineId.GGUF -> releaseGguf()
                else -> Unit
            }
        }
        if (engineId == EngineId.GEMMA || engineId == EngineId.GGUF) {
            activeHeavyLocal = engineId
        }
    }
}
