package com.lattice.edge.qa

import dev.lattice.edge.AppGraph
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.GemmaNpu

/** The LiteRT-LM runtime, measured through the app's own [GemmaEngine]. */
class LiteRTAdapter(private val graph: AppGraph) : ChatEngineAdapter(graph.gemma) {

    private val gemma: GemmaEngine get() = graph.gemma

    override val id: String = QaAdapter.LITERT

    override suspend fun describe(): AdapterInfo {
        val backend = graph.settings.snapshot().backend
        val samplerApplied = GemmaNpu.samplerAllowed(backend)
        return AdapterInfo(
            id = id,
            delegateBackend = backend.name.lowercase(),
            samplerApplied = samplerApplied,
            samplerNote = if (samplerApplied) {
                null
            } else {
                "an NPU-compiled model keeps its built-in sampler; a GPU or CPU fallback would still apply the sprint's settings"
            },
            modelFile = runCatching { gemma.activeModelFile().name }.getOrNull(),
            contextTokens = gemma.contextTokens.takeIf { it > 0 },
        )
    }

    override suspend fun prepare() {
        if (!gemma.available()) throw QaHarnessException("LiteRT-LM has no usable model file; import one in Settings first")
        val reason = gemma.load()
        if (reason != null) throw QaHarnessException("LiteRT-LM could not load its model: $reason")
        if (!gemma.isLoaded) throw QaHarnessException("LiteRT-LM did not report a loaded model")
    }

    override suspend fun release() {
        gemma.release()
    }
}
