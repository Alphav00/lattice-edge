package dev.lattice.edge.engine

import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    /**
     * Before a heavy engine that holds no model starts loading: a message when memory clearly cannot take
     * it ([MemoryAdmission]), else null. The load then fails fast with that message (#145).
     */
    private val admit: suspend (EngineId) -> String? = { null },
    /**
     * Clock for the idle unload ([releaseIdle]), in milliseconds. The app passes
     * `SystemClock.elapsedRealtime`, which keeps counting while the phone sleeps; the default (a monotonic
     * clock that may pause in deep sleep) is for tests and plain JVM use only.
     */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    /**
     * Before a cold load: a message when [EngineId]'s model can never fit this phone, whatever is freed
     * ([MemoryAdmission.capacity]), else null. Checked before any other engine is released, so an oversized
     * pick does not evict a working model first.
     */
    private val capacity: suspend (EngineId) -> String? = { null },
) {
    constructor(
        gemma: GemmaEngine,
        gguf: GgufEngine,
        fitsAlongside: suspend (EngineId) -> Boolean = { false },
        note: (String) -> Unit = {},
        admit: suspend (EngineId) -> String? = { null },
        now: () -> Long = { System.nanoTime() / 1_000_000 },
        capacity: suspend (EngineId) -> String? = { null },
    ) : this(
        releaseGemma = { gemma.release() },
        releaseGguf = { gguf.release() },
        validateGemma = { GemmaEngine.validateModelFile(gemma.activeModelFile()) },
        validateGguf = { gguf.validateRuntimeAndModel() },
        fitsAlongside = fitsAlongside,
        note = note,
        isLoaded = { id -> if (id == EngineId.GEMMA) gemma.isLoaded else gguf.isLoaded },
        admit = admit,
        now = now,
        capacity = capacity,
    )

    private val lock = Mutex()
    /** Heavy engines this coordinator let load and has not released, oldest first. */
    private val loaded = LinkedHashSet<EngineId>()
    /** Engines seen holding a model at a [prepareFor]; only these can be dropped as "released on its own". */
    private val seenLoaded = HashSet<EngineId>()
    @Volatile private var activeHeavyLocal: EngineId? = null
    /** When each heavy engine was last asked to run (every turn passes [prepareFor]). */
    private val lastUsed = HashMap<EngineId, Long>()
    /**
     * Releases taken out of [loaded] by [releaseIdle] or a shed that have not finished yet. [prepareFor] waits
     * for these: otherwise it would see the engine still holding its model, skip admission, and the release
     * would then unload it under a new turn or force a cold load that was never checked (Gemini #145 F1).
     */
    private val pendingRelease = HashMap<EngineId, CompletableDeferred<Unit>>()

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
    suspend fun prepareFor(engineId: EngineId) {
        while (true) {
            val waitFor = lock.withLock {
                pendingRelease[engineId] ?: run { prepareLocked(engineId); null }
            } ?: return
            // Outside the lock: the release waits for the engine's own lock, never for this one.
            waitFor.await()
        }
    }

    private suspend fun prepareLocked(engineId: EngineId) {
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
        val cold = heavy && engineId !in loaded && !isLoaded(engineId)
        // A model that can never fit this phone is refused before anything else is released (Gemini #145 F4).
        if (cold) {
            val tooBig = capacityOrNull(engineId)
            if (tooBig != null) {
                note("memory: ${engineId.name} not loaded: $tooBig")
                throw IllegalStateException(tooBig)
            }
        }
        if (others.isNotEmpty() && !resident) {
            if (heavy && fits(engineId)) {
                note("memory: ${engineId.name} loads alongside ${others.joinToString { it.name }}")
            } else {
                others.forEach { release(it) }
            }
        }
        if (heavy) {
            lastUsed[engineId] = now()
            // A cold load only, after the other engine was released above, so the memory it held counts as free.
            // Still listed in [loaded] means loaded or a load still running: its memory is already in use.
            if (cold) {
                val refusal = admitOrNull(engineId)
                if (refusal != null) {
                    note("memory: ${engineId.name} not loaded: $refusal")
                    throw IllegalStateException(refusal)
                }
            }
            loaded.remove(engineId)
            loaded.add(engineId)
            activeHeavyLocal = engineId
        }
    }

    /** The admission check; an error in the check itself never blocks a load, but a cancel still cancels. */
    private suspend fun admitOrNull(id: EngineId): String? = try {
        admit(id)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The capacity check; like [admitOrNull], an error in the check never blocks a load. */
    private suspend fun capacityOrNull(id: EngineId): String? = try {
        capacity(id)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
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
    suspend fun shedExtra() = shed(keepLast = true, why = "memory pressure")

    /**
     * The app went to the background under memory pressure: releases every heavy engine, the last one too.
     * Each release waits for a running turn (the engines' own locks), so no turn is cut off; the next ask
     * loads the model again.
     */
    suspend fun shedAll() = shed(keepLast = false, why = "app in background, memory pressure")

    /**
     * Releases heavy engines not asked to run for [idleMs] (#145), so a model does not sit in memory for
     * hours. The pick stays: the next ask loads the model again. A turn that starts during the release
     * waits for it and then reloads.
     */
    suspend fun releaseIdle(idleMs: Long) {
        val t = now()
        val idle = lock.withLock {
            takeForRelease(loaded.filter { t - (lastUsed[it] ?: t) >= idleMs })
        }
        if (idle.isEmpty()) return
        note("idle: unloaded ${idle.joinToString { it.name }}")
        releaseTaken(idle)
    }

    /** Under [lock]: takes [ids] out of [loaded] and marks each release pending for [prepareFor]. */
    private fun takeForRelease(ids: List<EngineId>): List<EngineId> {
        val taken = ids.filter { it !in pendingRelease }
        loaded.removeAll(taken.toSet())
        seenLoaded.removeAll(taken.toSet())
        taken.forEach { pendingRelease[it] = CompletableDeferred() }
        return taken
    }

    /** Outside [lock]: releases [ids] and wakes any [prepareFor] waiting on them, also on an error or a cancel. */
    private suspend fun releaseTaken(ids: List<EngineId>) {
        var error: Throwable? = null
        for (id in ids) {
            try {
                releaseOne(id)
            } catch (e: Throwable) {
                // Keep going: every taken engine must still clear its pending mark, or a turn waits forever.
                if (error == null) error = e
            } finally {
                withContext(NonCancellable) { lock.withLock { pendingRelease.remove(id)?.complete(Unit) } }
            }
        }
        error?.let { throw it }
    }

    private suspend fun releaseOne(id: EngineId) = when (id) {
        EngineId.GEMMA -> releaseGemma()
        EngineId.GGUF -> releaseGguf()
        else -> Unit
    }

    private suspend fun shed(keepLast: Boolean, why: String) {
        val extra = lock.withLock {
            val keep = if (keepLast) activeHeavyLocal else null
            takeForRelease(loaded.filter { it != keep })
        }
        if (extra.isEmpty()) return
        note("$why: released ${extra.joinToString { it.name }}")
        releaseTaken(extra)
    }

    companion object {
        /** A heavy engine not asked to run for this long is unloaded (#145). */
        const val IDLE_UNLOAD_MS = 10 * 60_000L
        /** How often the app checks for idle engines. */
        const val IDLE_CHECK_MS = 60_000L
    }
}
