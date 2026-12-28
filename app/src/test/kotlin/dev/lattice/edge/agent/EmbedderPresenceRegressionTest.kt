package dev.lattice.edge.agent

import dev.lattice.edge.decision.DecisionModels
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Regression test pack (Test 1 - Embedder presence).
 *
 * Expected state on landing:
 * - local_model_file_present_returns_vector_not_refusal: FAILS against a54e9fd3 because
 *   AicoreEmbedder only queries ML Kit GenAI Embeddings (AICore) and ignores the local
 *   embeddinggemma-2-740m.litertlm bundle file under models/decision/.
 * - local_model_file_absent_returns_honest_refusal: PASSES (returns null, nothing sent).
 */
class EmbedderPresenceRegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun local_model_file_present_returns_vector_not_refusal() = runBlocking {
        val modelsDir = tempFolder.newFolder("models")
        val decisionDir = DecisionModels.dir(modelsDir).apply { mkdirs() }
        val localBundle = File(decisionDir, DecisionModels.FILE_NAME).apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        assertTrue("Expected local bundle file to exist", localBundle.isFile)

        val embedder = AicoreEmbedder()
        val vector = embedder.embed("remember my Pixel proof checklist")
        assertNotNull(
            "Expected embedding vector when local embeddinggemma-2-740m.litertlm is present, " +
                "but got null refusal (AicoreEmbedder only checks AICore)",
            vector,
        )
        assertTrue("Expected non-empty embedding vector", vector!!.isNotEmpty())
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
