package dev.lattice.edge.agent

import dev.lattice.edge.decision.DecisionModels
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Regression test pack (Test 1 - Embedder presence & honest BM25 fallback).
 *
 * Pinned dependencies expose no raw FloatArray embedding API for local
 * embeddinggemma-2-740m.litertlm files, so AicoreEmbedder honestly returns null
 * (zero fake vectors). Opt-in BM25 lexical fallback allows Retriever callers
 * (such as AgentViewModel Summarise) to keep working offline with transparent labeling.
 */
class EmbedderPresenceRegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun absent_runtime_returns_null_and_bm25_fallback_serves_lexical_hits() = runBlocking {
        val modelsDir = tempFolder.newFolder("models")
        val decisionDir = DecisionModels.dir(modelsDir).apply { mkdirs() }
        val localBundle = File(decisionDir, DecisionModels.FILE_NAME).apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        assertTrue("Expected local bundle file to exist", localBundle.isFile)

        // Honest refusal from neural embedder: never emit fake vectors.
        val embedder = AicoreEmbedder()
        val vector = embedder.embed("remember my Pixel proof checklist")
        assertNull("Expected honest null refusal when no vector runtime is available", vector)

        // Opt-in BM25 lexical fallback serves relevant passages without refusing Summarise.
        val retriever = Retriever(embedder, allowBm25Fallback = true)
        val docs = listOf(
            Document(
                id = "doc-1",
                name = "checklist.txt",
                text = "Pixel proof checklist includes thermal gate, burst cap, and BM25 lexical fallback.",
            ),
            Document(
                id = "doc-2",
                name = "groceries.txt",
                text = "Buy apples, oats, coffee beans, and sparkling water for the weekend.",
            ),
        )
        val count = retriever.indexDocuments(docs)
        assertEquals(2, count)
        assertTrue("Expected BM25 fallback flag to be true", retriever.usedBm25Fallback)

        val hits = retriever.search("Pixel thermal gate checklist", topK = 1)
        assertEquals(1, hits.size)
        assertEquals("checklist.txt", hits.first().chunk.name)
        assertTrue("Expected positive BM25 score", hits.first().score > 0f)
    }

    @Test
    fun local_model_file_absent_returns_honest_refusal() = runBlocking {
        val modelsDir = tempFolder.newFolder("models-empty")
        assertNull(DecisionModels.installed(modelsDir))

        val embedder = AicoreEmbedder()
        val vector = embedder.embed("remember my Pixel proof checklist")
        assertNull("Expected honest null refusal when model file is absent", vector)
    }
}
