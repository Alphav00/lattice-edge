package dev.lattice.edge.data.memory

import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.embedding.Content
import com.google.mlkit.genai.embedding.EmbeddingGeneration
import com.google.mlkit.genai.embedding.EmbeddingModel
import com.google.mlkit.genai.embedding.EmbeddingRequest
import com.google.mlkit.genai.embedding.TaskConfig
import com.google.mlkit.genai.embedding.TextPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * [MemoryEmbedder] on the phone's own embedding model (EmbeddingGemma through ML Kit GenAI Embeddings
 * and AICore). The system service holds the model, so the app keeps no model file and no model memory
 * of its own. Used only when the model is already on the phone: this class never starts a download.
 *
 * API checked with javap against genai-embedding 1.0.0-alpha2: every call below is a suspend function,
 * vectors are float arrays, and [TaskConfig.RetrievalDocument] takes the title as a String.
 */
class AicoreMemoryEmbedder : MemoryEmbedder {
    private val mutex = Mutex()
    private var model: EmbeddingModel? = null
    private var signature: String? = null
    private var unavailableMemoized: Boolean = false

    /** Clears the memoized unavailable verdict so the caller may explicitly retry after model install. */
    suspend fun resetAvailability() = mutex.withLock {
        unavailableMemoized = false
        signature = null
        model?.let { runCatching { it.close() } }
        model = null
    }

    override suspend fun signature(): String? = mutex.withLock {
        signature?.let { return@withLock it }
        if (unavailableMemoized) return@withLock null
        val ready = acquire() ?: run {
            unavailableMemoized = true
            return@withLock null
        }
        model = ready
        ready.getModelSignature().also { signature = it }
    }

    override suspend fun embed(text: String, title: String?): FloatArray? {
        val ready = mutex.withLock { model } ?: return null
        val task = if (title == null) TaskConfig.RetrievalQuery() else TaskConfig.RetrievalDocument(title)
        return try {
            val request = EmbeddingRequest.Builder(Content(listOf(TextPart(text)))).setTaskConfig(task).build()
            ready.generateEmbedding(request).embedding.vector
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** The preferred model when it is AVAILABLE now; every other handle is closed. */
    private suspend fun acquire(): EmbeddingModel? {
        val models = try {
            EmbeddingGeneration.getEmbeddingModels()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        var selected: EmbeddingModel? = null
        for (candidate in models) {
            val name = runCatching { candidate.getModelSignature() }.getOrNull()
            if (selected == null && name != null && PREFERRED.any { it in name }) selected = candidate
        }
        if (selected == null) selected = models.firstOrNull()
        for (candidate in models) if (candidate !== selected) runCatching { candidate.close() }
        val chosen = selected ?: return null
        val available = try {
            chosen.checkStatus() == FeatureStatus.AVAILABLE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (!available) {
            runCatching { chosen.close() }
            return null
        }
        return chosen
    }

    private companion object {
        val PREFERRED = listOf("embedding_gemma_v2", "embedding_gemma_v1", "embedding_gemma")
    }
}
