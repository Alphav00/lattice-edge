package dev.lattice.edge.router

import dev.lattice.edge.engine.GemmaBackend
import dev.lattice.edge.model.EngineId

/**
 * Per-engine first-reply waits layered over the single configured wait ([FallbackPolicy.waitMillis]).
 * Pure: the Router sees only [FallbackPolicy.waitFor]; callers decide which overrides apply.
 */
object FallbackWaits {
    /**
     * First estimate, pending a device measurement (#68): on a Pixel 10 Gemma on NPU gave no first
     * token inside the 20 s default. Replace with a measured value once NPU first-token time is known.
     */
    const val GEMMA_NPU_WAIT_MILLIS = 60_000L

    /**
     * Returns [base] with Gemma's wait raised to [GEMMA_NPU_WAIT_MILLIS] when Gemma is on a slow path:
     * [backend] is NPU, or [onCpuFallback] (the engine fell back to CPU after GPU or NPU failed to
     * initialise; CPU is known to miss the default wait). If the user's own wait is already longer,
     * the user's wait is kept (the larger of the two wins). Every other engine keeps the configured wait.
     */
    fun forGemma(base: FallbackPolicy, backend: GemmaBackend, onCpuFallback: Boolean): FallbackPolicy =
        if (backend != GemmaBackend.NPU && !onCpuFallback) base
        else base.copy(
            engineWaitMillis = base.engineWaitMillis +
                (EngineId.GEMMA to maxOf(base.waitMillis, GEMMA_NPU_WAIT_MILLIS)),
        )

    /** Safety factor over the median warm first-token time. */
    const val MARGIN = 3

    /** A measured wait is never shorter than this, nor longer than [MAX_MEASURED_WAIT_MILLIS]. */
    const val MIN_MEASURED_WAIT_MILLIS = 8_000L
    const val MAX_MEASURED_WAIT_MILLIS = 120_000L

    /**
     * #274: each engine with at least [FirstTokenTimes.MIN_SAMPLES] warm samples waits [MARGIN] times its median
     * warm first-token time, plus its median load time when it is not loaded now ([loaded] false), between the
     * two limits above. The user's own wait stays a floor (the larger wins, as for [forGemma]): measured times
     * only ever lengthen a wait, so a slow engine is not abandoned early and no wrong-engine answer is added.
     * Engines without enough samples keep [base]'s wait. [backendOf] is the backend word the samples were stored under.
     */
    fun measured(
        base: FallbackPolicy,
        samples: Map<String, FirstTokenTimes.Samples>,
        backendOf: (EngineId) -> String?,
        loaded: (EngineId) -> Boolean,
    ): FallbackPolicy {
        var waits = base.engineWaitMillis
        for (id in EngineId.entries) {
            val s = samples[FirstTokenTimes.key(id, backendOf(id))] ?: continue
            if (s.warm.size < FirstTokenTimes.MIN_SAMPLES) continue
            val warm = FirstTokenTimes.median(s.warm) ?: continue
            val load = if (loaded(id)) 0L else FirstTokenTimes.median(s.load) ?: 0L
            val derived = (warm * MARGIN + load).coerceIn(MIN_MEASURED_WAIT_MILLIS, MAX_MEASURED_WAIT_MILLIS)
            waits = waits + (id to maxOf(base.waitFor(id), derived))
        }
        return base.copy(engineWaitMillis = waits)
    }
}
