package dev.lattice.edge.agent

import dev.lattice.edge.data.memory.AicoreMemoryEmbedder

/**
 * The agent's [Embedder], on the phone's own embedding model (EmbeddingGemma through ML Kit GenAI
 * Embeddings and AICore), the same service the memory search uses. No model file is shipped and no
 * download starts here: when the phone does not offer the model, [embed] returns null and retrieval
 * stays off, which is the fail-closed rule of [Retriever].
 *
 * [inner] is injectable so a JVM test can stand in for the phone.
 */
class AicoreEmbedder(
    private val inner: AicoreMemoryEmbedder = AicoreMemoryEmbedder(),
) : Embedder {
    /** True when the phone has a usable embedding model right now. */
    suspend fun ready(): Boolean = inner.signature() != null

    override suspend fun embed(text: String): FloatArray? {
        if (text.isBlank()) return null
        if (inner.signature() == null) return null
        return inner.embed(text, title = null)
    }

    override suspend fun embedDocument(text: String, title: String?): FloatArray? {
        if (text.isBlank()) return null
        if (inner.signature() == null) return null
        return inner.embed(text, title = title)
    }
}
