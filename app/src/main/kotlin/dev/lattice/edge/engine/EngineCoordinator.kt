package dev.lattice.edge.engine

import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates heavy local model runtimes ([GemmaEngine] and [GgufEngine]). Before one loads, the other is
 * released unless [fitsAlongside] says both fit in memory ([MemoryBudget]); then both stay loaded, so
 * Auto can hand over without a cold load. Under memory pressure [shedExtra] keeps only the last one.
 */
class EngineCoordinator(
    private val releaseGemma: suspend () -> Unit,
    private val releaseGguf: suspend () -> Unit,
    private val validateGemma: suspend () -> String?,
    private val validateGguf: suspend () -> String?,
    /** True when [EngineId] may load while the other heavy engine stays loaded; false keeps one at a time. */
    private val fitsAlongside: suspend (EngineId) -> Boolean = { false },
    /** Called with a short line for the Debug log when both stay loaded or one is shed. */
    private val note: (String) -> Unit = {},
    /**
     * Whether [EngineId]'s runtime really holds a model now. Engines also release themselves (a model switch,
     * a replaced file, dreaming, the keyboard) and a load can be cancelled, so [loaded] alone can drift.
     */
    private val isLoaded: (EngineId) -> Boolean = { true },
) {
    constructor(
        gemma: GemmaEngine,
        gguf: GgufEngine,
        fitsAlongside: suspend (EngineId) -> Boolean = { false },
        note: (String) -> Unit = {},
    ) : this(
        releaseGemma = { gemma.release() },
        releaseGguf = { gguf.release() },
        validateGemma = { GemmaEngine.validateModelFile(gemma.activeModelFile()) },
        validateGguf = { gguf.validateRuntimeAndModel() },
        fitsAlongside = fitsAlongside,
        note = note,
        isLoaded = { id -> if (id == EngineId.GEMMA) gemma.isLoaded else gguf.isLoaded },
    )

    private val lock = Mutex()
    /** Heavy engines this coordinator let load and has not released, oldest first. */
    private val loaded = LinkedHashSet<EngineId>()
    /** Engines seen holding a model at a [prepareFor]; only these can be dropped as "released on its own". */
    private val seenLoaded = HashSet<EngineId>()
    @Volatile private var activeHeavyLocal: EngineId? = null

    /** The heavy local engine loaded or picked last (read only; dreaming refuses when it is not Gemma). */
    val activeHeavy: EngineId? get() = activeHeavyLocal

    private val _localModelError = MutableStateFlow<String?>(null)
    val localModelError: StateFlow<String?> = _localModelError.asStateFlow()

    private suspend fun release(id: EngineId) {
        when (id) {
            EngineId.GEMMA -> releaseGemma()
            EngineId.GGUF -> releaseGguf()
            else -> Unit
        }
        loaded.remove(id)
        seenLoaded.remove(id)
    }

    /** Called when [ModelChoice] or the configured GGUF or .litertlm model path changes. */
    suspend fun onChoiceChanged(choice: ModelChoice) = lock.withLock {
        val target = (choice as? ModelChoice.Local)?.engine
        // A choice change frees every heavy engine but the target, also when the target was already the
        // active one and a second engine stayed loaded beside it; later loads may share memory again.
        (loaded + listOfNotNull(activeHeavyLocal)).filter { it != target }.distinct().forEach { release(it) }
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
     * Before [engineId] initializes: releases the other heavy local engine unless both fit
     * ([fitsAlongside]). The engines call this before each load (also under Auto and fallback), never
     * while holding their own locks.
     */
    suspend fun prepareFor(engineId: EngineId) = lock.withLock {
        val heavy = engineId == EngineId.GEMMA || engineId == EngineId.GGUF
        // Drop what an engine released on its own, so a reload beside the other engine is checked again.
        // An engine still loading (a cold load the Router stopped waiting for) was never seen loaded yet:
        // it stays listed, or it could finish untracked and nothing could release it later.
        for (id in loaded.toList()) {
            if (isLoaded(id)) seenLoaded.add(id)
            else if (seenLoaded.remove(id)) loaded.remove(id)
        }
        val others = (loaded + listOfNotNull(activeHeavyLocal)).filter { it != engineId }.distinct()
        // Already loaded and sharing memory: the budget check would count this engine's file a second time
        // (it is part of the memory in use now), so a pair that fit once would split on the next turn.
        val resident = heavy && engineId in loaded && isLoaded(engineId)
        if (others.isNotEmpty() && !resident) {
            if (heavy && fits(engineId)) {
                note("memory: ${engineId.name} loads alongside ${others.joinToString { it.name }}")
            } else {
                others.forEach { release(it) }
            }
        }
        if (heavy) {
            loaded.remove(engineId)
            loaded.add(engineId)
            activeHeavyLocal = engineId
        }
    }

    /** The budget check; an error means "does not fit", but a cancel still cancels. */
    private suspend fun fits(id: EngineId): Boolean = try {
        fitsAlongside(id)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /**
     * Memory pressure: releases every heavy engine but the one used last. The release itself waits for a
     * running turn, so it runs outside the coordinator lock: a fallback load must not queue behind it.
     */
    suspend fun shedExtra() {
        val extra = lock.withLock {
            val keep = activeHeavyLocal
            loaded.filter { it != keep }.also { loaded.removeAll(it.toSet()); seenLoaded.removeAll(it.toSet()) }
        }
        if (extra.isEmpty()) return
        note("memory pressure: released ${extra.joinToString { it.name }}")
        extra.forEach { id ->
            when (id) {
                EngineId.GEMMA -> releaseGemma()
                EngineId.GGUF -> releaseGguf()
                else -> Unit
            }
        }
    }
}
