package com.lattice.edge.qa

import dev.lattice.edge.AppGraph
import dev.lattice.edge.engine.GgufEngine

/** The llama.cpp runtime, measured through the app's own [GgufEngine]. */
class LlamaCppAdapter(private val graph: AppGraph) : ChatEngineAdapter(graph.gguf) {

    private val gguf: GgufEngine get() = graph.gguf

    override val id: String = QaAdapter.LLAMACPP

    override suspend fun describe(): AdapterInfo = AdapterInfo(
        id = id,
        // llama.cpp decodes on CPU threads; the JNI call takes the sprint's sampler settings.
        delegateBackend = "cpu",
        samplerApplied = true,
        modelFile = runCatching { gguf.activeModelFile().name }.getOrNull(),
        contextTokens = gguf.contextTokens.takeIf { it > 0 },
    )

    override suspend fun prepare() {
        if (!gguf.isNativeAvailable()) throw QaHarnessException("this build has no llama.cpp native library")
        if (!gguf.available()) throw QaHarnessException("GGUF has no usable model file; import one in Settings first")
        gguf.warmUp()
        if (!gguf.isLoaded) throw QaHarnessException("GGUF did not report a loaded model: ${gguf.state.value}")
    }

    override suspend fun release() {
        gguf.release()
    }
}
