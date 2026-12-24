package dev.lattice.edge.ui

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import dev.lattice.edge.decision.DecisionModels
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException

/**
 * Thin seam over LiteRT-LM 0.21.0 [EmbeddingEngine] so unit tests can verify lifecycle, prefixing,
 * fallback, and output-dimension checks without loading native libraries on the JVM.
 */
internal interface LiteRtEmbeddingBackend : AutoCloseable {
    fun embed(text: String, outputSize: Int): FloatArray
}

/**
 * Production backend wrapping com.google.ai.edge.litertlm.EmbeddingEngine (0.21.0).
 * Runs on CPU to avoid competing with the chat model lane and uses MRL outputSize truncation
 * with normalize = true per the EmbeddingGemma 2 contract.
 */
private class LiteRtEmbeddingEngineBackend(
    modelFile: File,
    cacheDir: File?,
) : LiteRtEmbeddingBackend {
    private val engine: EmbeddingEngine = EmbeddingEngine(
        EmbeddingEngineConfig(
            modelPath = modelFile.absolutePath,
            backend = Backend.CPU(),
            cacheDir = cacheDir?.absolutePath,
        ),
    ).also { it.initialize() }

    override fun embed(text: String, outputSize: Int): FloatArray {
        val options = EmbeddingOptions(
            normalize = true,
            outputSize = outputSize,
        )
        return engine.computeEmbedding(listOf(InputData.Text(text)), options).embedding
    }

    override fun close() {
        engine.close()
    }
}

/**
 * Real [ShadowEmbedder] powered by LiteRT-LM 0.21.0 [EmbeddingEngine] running the pinned
 * [DecisionModels.FILE_NAME] (embeddinggemma-2-740m.litertlm) bundle.
 *
 * Keeps [UnavailableShadowEmbedder] semantics when the bundle is missing, fails to load, or after
 * [close] has been called (returning null from [signature] and [embed]).
 * Ensures [PhiShadowContract.PREFIX] is applied exactly once even when invoked via [ShadowScorer].
 * Enforces exact [dim]-d finite unit-length vectors; wrong dimensions are refused, never reshaped.
 */
internal class LiteRtEmbeddingShadowEmbedder(
    private val modelFile: () -> File?,
    private val cacheDir: File? = null,
    private val dim: Int = PhiShadowContract.DIM,
    private val openBackend: (file: File, cacheDir: File?) -> LiteRtEmbeddingBackend = { file, cache ->
        LiteRtEmbeddingEngineBackend(file, cache)
    },
    private val fallback: ShadowEmbedder = UnavailableShadowEmbedder,
) : ShadowEmbedder, AutoCloseable {
    constructor(
        modelsDir: File,
        cacheDir: File? = null,
        dim: Int = PhiShadowContract.DIM,
    ) : this(
        modelFile = { DecisionModels.installed(modelsDir) },
        cacheDir = cacheDir,
        dim = dim,
    )

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private var backend: LiteRtEmbeddingBackend? = null
    private var openedPath: String? = null
    private var failedPath: String? = null

    override suspend fun signature(): String? {
        if (closed.get()) return fallback.signature()
        val file = safeModelFile() ?: return fallback.signature()
        synchronized(lock) {
            if (closed.get()) return fallback.signature()
            if (failedPath == file.absolutePath) return fallback.signature()
            return "$SIGNATURE_PREFIX:${file.name}@$dim"
        }
    }

    override suspend fun embed(text: String): FloatArray? {
        if (closed.get()) return fallback.embed(text)
        val input = normalizePrefixedInput(text)
        if (input.isBlank()) return null
        val file = safeModelFile() ?: return fallback.embed(text)
        return try {
            val active = synchronized(lock) {
                if (closed.get()) return fallback.embed(text)
                if (failedPath == file.absolutePath) return fallback.embed(text)
                val existing = backend
                if (existing != null && openedPath == file.absolutePath) {
                    existing
                } else {
                    closeLocked()
                    openBackend(file, cacheDir).also {
                        backend = it
                        openedPath = file.absolutePath
                    }
                }
            }
            val raw = active.embed(input, dim)
            validateVector(raw, dim)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            synchronized(lock) {
                failedPath = file.absolutePath
                closeLocked()
            }
            fallback.embed(text)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lock) {
            closeLocked()
        }
    }

    private fun closeLocked() {
        val current = backend
        backend = null
        openedPath = null
        if (current != null) {
            runCatching { current.close() }
        }
    }

    private fun safeModelFile(): File? = runCatching { modelFile() }.getOrNull()?.takeIf { it.isFile }

    internal companion object {
        const val SIGNATURE_PREFIX = "litertlm-0.21.0"

        /** Trims input and applies [PhiShadowContract.PREFIX] once (idempotent if already prefixed). */
        fun normalizePrefixedInput(text: String): String {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return ""
            return if (trimmed.startsWith(PhiShadowContract.PREFIX)) trimmed
            else PhiShadowMath.prefixed(trimmed)
        }

        /** Accepts only exact [dim]-length finite unit-length vectors; refuses everything else. */
        fun validateVector(vector: FloatArray, dim: Int = PhiShadowContract.DIM): FloatArray? {
            if (vector.size != dim) return null
            for (v in vector) {
                if (!v.isFinite()) return null
            }
            return if (PhiShadowMath.isContractVector(vector)) vector else null
        }
    }
}
